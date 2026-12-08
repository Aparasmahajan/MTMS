package io.mtms.application;

import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.AccessTokenIssuer;
import io.mtms.application.port.PasswordHasher;
import io.mtms.application.port.SessionRepository;
import io.mtms.domain.model.Tenancy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sign in, refresh, sign out, and accepting an invitation.
 *
 * <p>A port of {@code lib/server/sessions.ts}. Two rules here are worth more than the rest of the
 * file: the login response never says which half was wrong, and a replayed refresh token takes
 * down its whole family.
 */
@Service
public class AuthenticationService {

  private static final Logger log = LoggerFactory.getLogger(AuthenticationService.class);

  private final AccessRepository access;
  private final SessionRepository sessions;
  private final PasswordHasher passwords;
  private final AccessTokenIssuer tokens;
  private final Duration refreshTokenLifetime;

  /**
   * A well-formed hash of a password nobody has. Only ever used to spend time.
   *
   * <p>Computed at construction rather than hard-coded so it always matches whatever parameters
   * the injected hasher is configured with. A stale constant would burn the wrong amount of time
   * and quietly reintroduce the timing difference it exists to hide.
   */
  private final String dummyHash;

  /**
   * The lifetime arrives as a plain {@link Duration}, not as the properties object that holds it.
   * This package must not import from {@code infrastructure} — see the note in {@code
   * MtmsApplication} — and a use case needing one value has no business depending on the whole
   * configuration class to get it.
   */
  public AuthenticationService(
      AccessRepository access,
      SessionRepository sessions,
      PasswordHasher passwords,
      AccessTokenIssuer tokens,
      @org.springframework.beans.factory.annotation.Value("${mtms.security.refresh-token-lifetime:30d}")
          Duration refreshTokenLifetime) {
    this.access = access;
    this.sessions = sessions;
    this.passwords = passwords;
    this.tokens = tokens;
    this.refreshTokenLifetime = refreshTokenLifetime;
    this.dummyHash = passwords.hash(SecureTokens.random());
  }

  /** What a successful login or refresh hands back to the HTTP layer. */
  public record Session(
      String accessToken,
      long accessExpiresInSeconds,
      String refreshToken,
      Instant refreshExpiresAt,
      UUID userId,
      UUID tenantId) {}

  // ---------------------------------------------------------------------------
  // Login
  // ---------------------------------------------------------------------------

  /**
   * Signs in with an email and a password.
   *
   * <p>Every failure below returns the same message. Distinguishing "no such account" from "wrong
   * password" turns the login form into a directory of who has an account here, and the
   * convenience to a legitimate user who mistyped is not worth that.
   *
   * <p>The password is verified even when no user matched, against a dummy hash. Returning early
   * would make a miss measurably faster than a hit, and a timing difference is a directory too.
   */
  @Transactional
  public Session login(String email, String password) {
    // Every seat of the account, the organisation it was last in first. The password is the
    // account's, so it is checked once.
    List<Tenancy.UserWithSecret> seats = access.findByEmail(email);

    if (seats.isEmpty()) {
      // Same work either way, so the answer takes the same time whether or not the address is
      // known: otherwise the timing alone says which emails have accounts.
      passwords.matches(password, dummyHash);
      throw wrongCredentials();
    }

    Tenancy.UserWithSecret account = seats.get(0);
    String hash = account.passwordHash();
    if (hash == null || hash.isEmpty() || !passwords.matches(password, hash)) {
      throw wrongCredentials();
    }

    boolean superAdmin = account.user().isSuperAdmin();
    Optional<Tenancy.UserWithSecret> open =
        seats.stream()
            .filter(seat -> seat.user().status() == Tenancy.UserStatus.ACTIVE)
            .filter(
                seat ->
                    superAdmin
                        || !SuspendedOrganisations.isSuspended(access, seat.user().tenantId()))
            .findFirst();

    if (open.isEmpty()) {
      // Active somewhere, but only in suspended organisations: say so, as before. Deactivated or
      // never accepted everywhere: the same answer as a wrong password, which is what
      // deactivation has always looked like from the sign-in screen.
      boolean activeButSuspended =
          seats.stream().anyMatch(seat -> seat.user().status() == Tenancy.UserStatus.ACTIVE);
      if (activeButSuspended) {
        throw new ServiceException(
            ServiceException.Code.UNAUTHENTICATED, SuspendedOrganisations.MESSAGE);
      }
      throw wrongCredentials();
    }

    Tenancy.User user = open.get().user();
    access.recordLogin(user.id(), Instant.now());
    return issue(user.id(), user.tenantId(), UUID.randomUUID());
  }

  private static ServiceException wrongCredentials() {
    return new ServiceException(
        ServiceException.Code.UNAUTHENTICATED, "That email and password do not match.");
  }

  /** The organisations this account can open now: active seats in live organisations. */
  public List<Tenancy.Seat> organisationsOf(UUID userId) {
    boolean superAdmin =
        access.findUserWithSecret(userId).map(found -> found.user().isSuperAdmin()).orElse(false);
    return access.seatsOf(userId).stream().filter(seat -> seat.isOpen(superAdmin)).toList();
  }

  /**
   * Moves a signed-in person to another organisation their account is seated in.
   *
   * <p>A new session for that seat, and the old one ends: a session belongs to one seat, and every
   * access check reads the organisation from it. Nothing is asked for again — the account is the
   * same person, already signed in.
   */
  @Transactional
  public Session switchOrganisation(UUID userId, UUID targetTenantId, String presentedToken) {
    Tenancy.User me =
        access
            .findUserWithSecret(userId)
            .map(Tenancy.UserWithSecret::user)
            .orElseThrow(
                () ->
                    new ServiceException(
                        ServiceException.Code.UNAUTHENTICATED,
                        "Your account is no longer available. Sign in again."));

    Tenancy.Seat seat =
        access.seatsOf(userId).stream()
            .filter(candidate -> candidate.tenantId().equals(targetTenantId))
            .findFirst()
            .orElseThrow(() -> ServiceException.notFound("You are not in that organisation."));

    if (seat.status() == Tenancy.UserStatus.INVITED) {
      throw ServiceException.forbidden(
          "You have been invited to " + seat.tenantName()
              + " but have not accepted yet. Open the invitation link to join.");
    }
    if (seat.status() == Tenancy.UserStatus.DEACTIVATED) {
      throw ServiceException.forbidden("Your access to " + seat.tenantName() + " has been removed.");
    }
    if (!seat.isOpen(me.isSuperAdmin())) {
      throw ServiceException.forbidden(SuspendedOrganisations.MESSAGE);
    }

    logout(presentedToken);
    access.recordLogin(seat.userId(), Instant.now());
    return issue(seat.userId(), seat.tenantId(), UUID.randomUUID());
  }


  // ---------------------------------------------------------------------------
  // Refresh
  // ---------------------------------------------------------------------------

  /**
   * Exchanges a refresh token for a new pair.
   *
   * <p>Rotation: the presented token is spent and a successor is issued in the same family. If a
   * token that has <em>already</em> been spent comes back, either the legitimate holder is
   * retrying after a dropped response or somebody stole it and is racing the real user. There is
   * no way to tell which from the request, so the whole family is revoked and both of them sign
   * in again. Annoying once; the alternative is an attacker holding a session indefinitely.
   */
  @Transactional
  public Session refresh(String presentedToken) {
    String hash = passwords.sha256(presentedToken);
    Instant now = Instant.now();

    Tenancy.RefreshToken stored =
        sessions
            .findByHash(hash)
            .orElseThrow(
                () ->
                    new ServiceException(
                        ServiceException.Code.UNAUTHENTICATED,
                        "Your session has expired. Sign in again."));

    if (stored.isSpent()) {
      log.warn(
          "Refresh token replay detected for user {} — revoking family {}",
          stored.userId(),
          stored.familyId());
      sessions.revokeFamily(stored.familyId(), now);
      throw new ServiceException(
          ServiceException.Code.UNAUTHENTICATED,
          "That session was already used elsewhere. Sign in again.");
    }

    if (!stored.isUsableAt(now)) {
      throw new ServiceException(
          ServiceException.Code.UNAUTHENTICATED, "Your session has expired. Sign in again.");
    }

    // Checked before the token is spent, so lifting the suspension leaves the session usable.
    access.findUser(stored.tenantId(), stored.userId())
        .ifPresent(user -> SuspendedOrganisations.refuse(access, user));

    sessions.markUsed(stored.id(), now);
    return issue(stored.userId(), stored.tenantId(), stored.familyId());
  }

  /** Signing out ends every session from that login, not just this tab. */
  @Transactional
  public void logout(String presentedToken) {
    if (presentedToken == null || presentedToken.isBlank()) {
      return;
    }
    sessions
        .findByHash(passwords.sha256(presentedToken))
        .ifPresent(token -> sessions.revokeFamily(token.familyId(), Instant.now()));
  }

  // ---------------------------------------------------------------------------
  // Invitations
  // ---------------------------------------------------------------------------

  /**
   * What an invitation link is for, so the page can ask the right questions before anything is
   * sent: a new account (set a password, confirm your name), an existing account joining
   * another organisation (enter your password), or a password reset. Holding the link is the
   * only thing that shows this, and it shows nothing the link's holder could not learn by using
   * it.
   */
  public record InvitationPreview(
      String organisation, String email, String displayName, String kind) {}

  @Transactional(readOnly = true)
  public InvitationPreview previewInvitation(String token) {
    Tenancy.UserWithSecret seat = invitedSeat(token);
    String hash = seat.passwordHash();
    boolean hasPassword = hash != null && !hash.isEmpty();
    String kind =
        seat.user().status() != Tenancy.UserStatus.INVITED
            ? "reset"
            : hasPassword ? "join" : "new";
    String organisation =
        access.findTenant(seat.user().tenantId()).map(Tenancy.Tenant::name).orElse("");
    return new InvitationPreview(
        organisation, seat.user().email(), seat.user().displayName(), kind);
  }

  /** The seat a link belongs to, refused when the link is unknown, expired or its seat removed. */
  private Tenancy.UserWithSecret invitedSeat(String token) {
    Tenancy.UserWithSecret seat =
        access
            .findByInviteTokenHash(passwords.sha256(token == null ? "" : token))
            .orElseThrow(
                () ->
                    ServiceException.validation(
                        "That invitation link is not valid. Ask for a new one."));
    if (seat.inviteExpiresAt() == null || seat.inviteExpiresAt().isBefore(Instant.now())) {
      throw ServiceException.validation("That invitation has expired. Ask for a new one.");
    }
    if (seat.user().status() == Tenancy.UserStatus.DEACTIVATED) {
      throw ServiceException.validation(
          "This account has been removed from the organisation. Ask an administrator to restore"
              + " it.");
    }
    return seat;
  }

  /**
   * Accepts an invitation: sets the password — or, for an account that already has one, checks
   * it — activates the seat, and signs the person in there.
   *
   * <p>A new account may also give its own name ({@code displayName}, optional): whoever invited
   * them typed it, and may have typed an email or a nickname. An existing account keeps its name,
   * which it changes on its profile; a reset link changes no name.
   *
   * <p>The token is looked up by its sha256 — the token itself was never stored — and cleared on
   * use, so a link works exactly once.
   */
  @Transactional
  public Session acceptInvitation(String token, String password) {
    return acceptInvitation(token, password, null);
  }

  @Transactional
  public Session acceptInvitation(String token, String password, String displayName) {
    // Deactivated after the link was issued: the link must not be a way back in.
    Tenancy.UserWithSecret seat = invitedSeat(token);

    SuspendedOrganisations.refuse(access, seat.user());

    String hash = seat.passwordHash();
    boolean hasPassword = hash != null && !hash.isEmpty();

    // Checked before anything is written, so a taken name leaves the link usable.
    boolean newAccount = seat.user().status() == Tenancy.UserStatus.INVITED && !hasPassword;
    String name = seat.user().displayName();
    if (newAccount && displayName != null && !displayName.isBlank()) {
      name = PersonNames.clean(displayName);
      if (!name.equals(seat.user().displayName())) {
        PersonNames.requireFree(access, name, seat.user().email());
      }
    }

    if (seat.user().status() == Tenancy.UserStatus.INVITED && hasPassword) {
      // Joining another organisation with an account that already has a password. The link
      // proves the invitation, not the person: it went through an administrator's hands, and if
      // it could set the password it would hand that administrator the account in every other
      // organisation too. So it asks for the password the account already has.
      if (password == null || !passwords.matches(password, hash)) {
        throw ServiceException.validation(
            "You already have an account with this email address. Enter its password to join."
                + " If you have forgotten it, use \u201cForgot password\u201d on the sign-in page.");
      }
    } else {
      // A first password, or a reset link (an active seat).
      if (password == null || password.length() < 10) {
        throw ServiceException.validation("Choose a password of at least 10 characters.");
      }
      access.updatePassword(seat.user().id(), passwords.hash(password));
    }

    access.clearInviteToken(seat.user().id());

    Tenancy.User activated = seat.user();
    access.updateUser(
        new Tenancy.User(
            activated.id(), activated.tenantId(), activated.email(), name,
            activated.isSuperAdmin(), Tenancy.UserStatus.ACTIVE, activated.lastLoginAt(),
            activated.createdAt()));
    if (!name.equals(activated.displayName())) {
      // The invitation row and anything recorded under the invited name follow.
      access.rewriteRecordedName(activated.id(), activated.displayName(), name);
    }

    access
        .findPendingInvitation(activated.tenantId(), activated.email())
        .ifPresent(invitation -> access.markInvitationAccepted(invitation.id(), Instant.now()));

    access.recordLogin(activated.id(), Instant.now());
    return issue(activated.id(), activated.tenantId(), UUID.randomUUID());
  }


  // ---------------------------------------------------------------------------

  /** Issues an access token plus a fresh refresh token in the given family. */
  private Session issue(UUID userId, UUID tenantId, UUID familyId) {
    Instant now = Instant.now();
    Instant expiresAt = now.plus(refreshTokenLifetime);

    String refreshToken = SecureTokens.random();
    sessions.insert(
        new Tenancy.RefreshToken(
            UUID.randomUUID(),
            passwords.sha256(refreshToken),
            userId,
            tenantId,
            familyId,
            now,
            expiresAt,
            null,
            null));

    return new Session(
        tokens.issue(new AccessTokenIssuer.Claims(userId, tenantId)),
        tokens.lifetimeSeconds(),
        refreshToken,
        expiresAt,
        userId,
        tenantId);
  }

}
