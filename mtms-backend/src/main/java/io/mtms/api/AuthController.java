package io.mtms.api;

import io.mtms.application.AuthenticationService;
import io.mtms.application.AuthenticationService.Session;
import io.mtms.application.usecase.AccountUseCases;
import io.mtms.infrastructure.security.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.Valid;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The five endpoints that can be reached without a session, because they are how you get one.
 *
 * <p>Tokens are returned in the body <em>and</em> set as cookies. The browser client uses the
 * cookies — {@code httpOnly}, so an injected script cannot read them — and scripted clients such
 * as the drift agents use the body and send an {@code Authorization} header.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

  private final AuthenticationService authentication;
  private final AccountUseCases accounts;
  private final boolean secureCookies;

  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(AuthController.class);

  /** One worker, a short bounded queue, overflow discarded. See {@link #forgotPassword}. */
  private final java.util.concurrent.ExecutorService resetQueue =
      new java.util.concurrent.ThreadPoolExecutor(
          1,
          1,
          0L,
          java.util.concurrent.TimeUnit.MILLISECONDS,
          new java.util.concurrent.ArrayBlockingQueue<>(100),
          runnable -> {
            Thread thread = new Thread(runnable, "password-reset");
            thread.setDaemon(true);
            return thread;
          },
          new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

  public AuthController(
      AuthenticationService authentication,
      AccountUseCases accounts,
      @Value("${mtms.security.secure-cookies:true}") boolean secureCookies) {
    this.authentication = authentication;
    this.accounts = accounts;
    this.secureCookies = secureCookies;
  }

  public record LoginRequest(@Email @NotBlank String email, @NotBlank String password) {}

  public record AcceptInviteRequest(
      @NotBlank String token, @NotBlank String password, String displayName) {}

  public record InvitationRequest(@NotBlank String token) {}

  /**
   * What an invitation link is for — a new account, joining with an existing one, or a reset —
   * and the name it was issued under. POST so the token stays out of access logs.
   */
  @PostMapping("/invitation")
  public ApiResponse.Success<AuthenticationService.InvitationPreview> invitation(
      @Valid @RequestBody InvitationRequest request) {
    return ApiResponse.ok(authentication.previewInvitation(request.token()));
  }

  @PostMapping("/login")
  public ResponseEntity<ApiResponse.Success<Map<String, Object>>> login(
      @Valid @RequestBody LoginRequest request) {
    return withSession(authentication.login(request.email(), request.password()));
  }

  @PostMapping("/refresh")
  public ResponseEntity<ApiResponse.Success<Map<String, Object>>> refresh(
      HttpServletRequest request) {

    String token =
        Cookies.read(request, Cookies.REFRESH)
            .orElseThrow(
                () ->
                    new io.mtms.application.ServiceException(
                        io.mtms.application.ServiceException.Code.UNAUTHENTICATED,
                        "No session to refresh. Sign in again."));

    return withSession(authentication.refresh(token));
  }

  @PostMapping("/logout")
  public ResponseEntity<ApiResponse.Success<Map<String, Object>>> logout(
      HttpServletRequest request) {

    Cookies.read(request, Cookies.REFRESH).ifPresent(authentication::logout);

    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, Cookies.clearAccess(secureCookies).toString())
        .header(HttpHeaders.SET_COOKIE, Cookies.clearRefresh(secureCookies).toString())
        .body(ApiResponse.ok(Map.of("signed_out", true)));
  }

  @PostMapping("/accept-invite")
  public ResponseEntity<ApiResponse.Success<Map<String, Object>>> acceptInvite(
      @Valid @RequestBody AcceptInviteRequest request) {
    return withSession(authentication.acceptInvitation(
            request.token(), request.password(), request.displayName()));
  }

  public record SwitchOrganisationRequest(@NotBlank String tenantId) {}

  /**
   * Moves the signed-in person to another organisation their account is in, with a new session
   * there. Not one of the open routes: it needs a session to move.
   *
   * <p>Takes the session's principal, not an {@link io.mtms.application.Actor}: building an actor
   * needs a project to open, and the person who most needs to switch is the one whose current
   * organisation has none for them. The target seat is checked in the service.
   */
  @PostMapping("/switch-organisation")
  public ResponseEntity<ApiResponse.Success<Map<String, Object>>> switchOrganisation(
      @Valid @RequestBody SwitchOrganisationRequest body, HttpServletRequest request) {

    java.util.UUID target;
    try {
      target = java.util.UUID.fromString(body.tenantId().trim());
    } catch (IllegalArgumentException e) {
      throw io.mtms.application.ServiceException.validation("That is not an organisation id.");
    }
    String presented = Cookies.read(request, Cookies.REFRESH).orElse(null);
    return withSession(authentication.switchOrganisation(principal().userId(), target, presented));
  }

  /**
   * The organisations this account can open, and which one the session is in. Read by the
   * "nothing to open here" screen, which has no snapshot to take the list from.
   */
  @GetMapping("/organisations")
  public ApiResponse.Success<Map<String, Object>> organisations() {
    AuthenticatedUser me = principal();
    return ApiResponse.ok(
        Map.of(
            "current_id", me.tenantId().toString(),
            "organisations",
            authentication.organisationsOf(me.userId()).stream()
                .map(
                    seat ->
                        Map.of("id", seat.tenantId().toString(), "name", seat.tenantName()))
                .toList()));
  }

  private static AuthenticatedUser principal() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null
        || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
      throw new io.mtms.application.ServiceException(
          io.mtms.application.ServiceException.Code.UNAUTHENTICATED,
          "Your session has expired. Sign in again.");
    }
    return user;
  }

  public record ForgotPasswordRequest(@Email @NotBlank String email) {}

  /**
   * Sends a reset link, if there is an account behind the address.
   *
   * <p><strong>The reply is the same in every case</strong> — same status, same body, whether the
   * address has an account, belongs to a removed one, or was invented. This endpoint is reachable
   * without signing in, so anything that varies with the answer is a way to enumerate who works
   * here, at whatever rate the network allows.
   *
   * <p>Which is why it returns {@code {sent: true}} rather than something truthful. The sentence
   * on the screen is written to match: "if that address has an account, a link is on its way".
   * The cost is that a mistyped address looks exactly like a mail delay, and that is the trade
   * being made deliberately.
   *
   * <p>The {@code @Email} constraint is the one thing that <em>does</em> vary, and it is safe:
   * it says nothing about whether an account exists, only that the text is not an address.
   *
   * <p>Until a mail host is configured the link goes to the log and nowhere else — see {@code
   * LoggingMailer}. On this endpoint, unlike an administrator issuing a reset from the Access
   * screen, there is nobody on the other side to read it off a screen, so a deployment without
   * {@code MTMS_MAIL_HOST} has this route switched on and doing nothing a user can see. That is
   * stated in {@code deploy/api.env.example}.
   */
  @PostMapping("/forgot-password")
  public ApiResponse.Success<Map<String, Object>> forgotPassword(
      @Valid @RequestBody ForgotPasswordRequest request) {

    // Off the request thread, so the answer takes the same time whether or not an account
    // exists. Run inline, an unknown address returned after one SELECT and a real one after an
    // UPDATE and an SMTP round trip of up to tens of seconds: an account-enumeration oracle on
    // an unauthenticated endpoint, contradicting everything the method promises. The queue is
    // bounded and drops on overflow, so a flood costs at most a full queue, never a thread each.
    String email = request.email();
    try {
      resetQueue.execute(
          () -> {
            try {
              accounts.requestPasswordReset(email);
            } catch (RuntimeException failure) {
              log.warn("Password reset request failed", failure);
            }
          });
    } catch (java.util.concurrent.RejectedExecutionException full) {
      log.warn("Password reset queue full; request dropped");
    }
    return ApiResponse.ok(Map.of("sent", true));
  }

  private ResponseEntity<ApiResponse.Success<Map<String, Object>>> withSession(Session session) {
    Duration refreshLifetime = Duration.between(Instant.now(), session.refreshExpiresAt());

    return ResponseEntity.ok()
        .header(
            HttpHeaders.SET_COOKIE,
            Cookies.access(session.accessToken(), session.accessExpiresInSeconds(), secureCookies)
                .toString())
        .header(
            HttpHeaders.SET_COOKIE,
            Cookies.refresh(session.refreshToken(), refreshLifetime, secureCookies).toString())
        .body(
            ApiResponse.ok(
                Map.of(
                    "access_token", session.accessToken(),
                    "expires_in", session.accessExpiresInSeconds(),
                    "user_id", session.userId().toString(),
                    "tenant_id", session.tenantId().toString())));
  }
}
