package io.mtms.application.port;

import io.mtms.domain.model.Tenancy;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Organisations, people, roles, memberships and invitations. */
public interface AccessRepository {

  AccessData load(UUID tenantId);

  // --- Tenants ---------------------------------------------------------------

  Optional<Tenancy.Tenant> findTenant(UUID tenantId);

  List<Tenancy.Tenant> findAllTenants();

  void insertTenant(Tenancy.Tenant tenant);

  void updateTenantStatus(UUID tenantId, Tenancy.TenantStatus status);

  // --- Users -----------------------------------------------------------------

  /**
   * Every seat of the account with this email, across organisations, case-insensitively. The
   * organisation the account was last in comes first, so signing in lands there.
   *
   * <p>The password on each is the account's, so it is the same on all of them.
   */
  List<Tenancy.UserWithSecret> findByEmail(String email);

  Optional<Tenancy.Account> findAccount(String email);

  /** The email of the account already using this name, case-insensitively, if any. */
  Optional<String> emailOfAccountNamed(String displayName);

  /** Every seat held by the account behind this one, this one included. */
  List<Tenancy.Seat> seatsOf(UUID userId);

  /**
   * Rewrites the copies of a name kept as text on records — audit, ticks, sign-offs, ticket
   * history — in every organisation the account behind {@code userId} is seated in. Safe only
   * because names are unique, which the callers check first.
   */
  void rewriteRecordedName(UUID userId, String oldName, String newName);

  Optional<Tenancy.UserWithSecret> findUserWithSecret(UUID userId);

  Optional<Tenancy.User> findUser(UUID tenantId, UUID userId);

  List<Tenancy.User> findUsers(UUID tenantId);

  /**
   * Inserts a seat. If an account with this email exists the seat joins it, and the account's
   * name and password are kept: the name, password and super-admin flag on {@code user} are used
   * only to create a new account.
   */
  void insertUser(Tenancy.UserWithSecret user);

  /**
   * The seat's status, plus the account's name and email — which therefore change on every seat
   * the account holds. The super-admin flag is not written: it is set outside the application.
   */
  void updateUser(Tenancy.User user);

  /** The account's password, so every seat it holds. */
  void updatePassword(UUID userId, String passwordHash);

  /** Stamps the account, and remembers this seat's organisation as the one to land in next time. */
  void recordLogin(UUID userId, java.time.Instant at);

  /** By the sha256 of the token, never by the token — see the invitations note in the schema. */
  Optional<Tenancy.UserWithSecret> findByInviteTokenHash(String tokenHash);

  void clearInviteToken(UUID userId);

  /**
   * Issues a fresh invitation token for somebody who has not accepted yet.
   *
   * <p>Needed because the token itself is never stored — only its sha256 — so a link that was
   * lost before it was copied cannot be shown again by any screen or any query. Reissuing
   * replaces the hash, which invalidates the old link and produces a new one, and it is the only
   * repair there is short of deleting the account and recreating it.
   */
  void setInviteToken(UUID userId, String tokenHash, java.time.Instant expiresAt);

  // --- Roles -----------------------------------------------------------------

  List<Tenancy.Role> roles(UUID tenantId);

  Optional<Tenancy.Role> role(UUID tenantId, UUID roleId);

  Optional<Tenancy.Role> roleByKey(UUID tenantId, String key);

  void insertRole(Tenancy.Role role);

  void updateRolePermissions(UUID roleId, java.util.Set<io.mtms.domain.PermissionKey> permissions);

  /** Name, note and description. The key never moves — memberships and step gates point at it. */
  void updateRoleDetails(UUID roleId, String name, String note, String description);

  /**
   * Hides a role, or brings it back.
   *
   * <p>Never a delete. A role that was ever used is referenced by memberships, by the steps it
   * gates and by the owner rows that name it as a team; removing it would take those with it and
   * rewrite history to say the access never existed. {@code null} un-hides.
   */
  void setRoleArchived(UUID roleId, java.time.Instant archivedAt);

  // --- Memberships -----------------------------------------------------------

  List<Tenancy.Membership> memberships(UUID tenantId);

  List<Tenancy.Membership> membershipsOf(UUID userId);

  Optional<Tenancy.Membership> membership(UUID tenantId, UUID membershipId);

  void insertMembership(Tenancy.Membership membership);

  void updateMembershipRole(UUID membershipId, UUID roleId);

  void deleteMembership(UUID membershipId);

  // --- Invitations -----------------------------------------------------------

  List<Tenancy.Invitation> invitations(UUID tenantId);

  void insertInvitation(Tenancy.Invitation invitation);

  void markInvitationAccepted(UUID invitationId, java.time.Instant at);

  Optional<Tenancy.Invitation> findPendingInvitation(UUID tenantId, String email);
}
