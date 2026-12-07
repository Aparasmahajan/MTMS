package io.mtms.infrastructure.persistence.memory;

import io.mtms.application.port.AccessData;
import io.mtms.application.port.AccessRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Tenancy;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/** Organisations, people, roles and memberships, over {@link InMemoryDatabase}. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "memory", matchIfMissing = true)
public class InMemoryAccessRepository implements AccessRepository {

  private final InMemoryDatabase db;

  public InMemoryAccessRepository(InMemoryDatabase db) {
    this.db = db;
  }

  @Override
  public AccessData load(UUID tenantId) {
    return new AccessData(
        roles(tenantId), findUsers(tenantId), memberships(tenantId), invitations(tenantId));
  }

  // --- Tenants ---------------------------------------------------------------

  @Override
  public Optional<Tenancy.Tenant> findTenant(UUID tenantId) {
    return db.tenants.stream().filter(t -> t.id().equals(tenantId)).findFirst();
  }

  @Override
  public List<Tenancy.Tenant> findAllTenants() {
    return List.copyOf(db.tenants);
  }

  @Override
  public void insertTenant(Tenancy.Tenant tenant) {
    db.tenants.add(tenant);
  }

  @Override
  public void updateTenantStatus(UUID tenantId, Tenancy.TenantStatus status) {
    for (int i = 0; i < db.tenants.size(); i++) {
      Tenancy.Tenant tenant = db.tenants.get(i);
      if (tenant.id().equals(tenantId)) {
        db.tenants.set(
            i,
            new Tenancy.Tenant(
                tenant.id(), tenant.name(), tenant.slug(), status, tenant.createdAt()));
        return;
      }
    }
  }

  // --- Users -----------------------------------------------------------------
  //
  // One account per email, as V11 has it in MySQL. Here the account is not a separate list: the
  // seats that share an email ARE the account, and every account-level field (email, name,
  // password, super-admin flag, last sign-in) is written to all of them at once, so any one seat
  // reads the same as the account would.

  /** Account (lower-cased email) → the organisation it was last in. */
  private final Map<String, UUID> lastTenant = new ConcurrentHashMap<>();

  private static String key(String email) {
    return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
  }

  private List<Tenancy.UserWithSecret> seatsWithEmail(String email) {
    String wanted = key(email);
    return db.users.stream().filter(u -> key(u.user().email()).equals(wanted)).toList();
  }

  @Override
  public List<Tenancy.UserWithSecret> findByEmail(String email) {
    UUID last = lastTenant.get(key(email));
    return seatsWithEmail(email).stream()
        .sorted(
            Comparator.comparing(
                    (Tenancy.UserWithSecret u) -> !u.user().tenantId().equals(last))
                .thenComparing(u -> u.user().createdAt(), Comparator.nullsLast(Comparator.naturalOrder())))
        .toList();
  }

  @Override
  public Optional<Tenancy.Account> findAccount(String email) {
    return seatsWithEmail(email).stream()
        .findFirst()
        .map(
            u ->
                new Tenancy.Account(
                    key(u.user().email()),
                    u.user().displayName(),
                    u.passwordHash() != null && !u.passwordHash().isEmpty(),
                    u.user().isSuperAdmin()));
  }

  @Override
  public Optional<String> emailOfAccountNamed(String displayName) {
    String wanted = displayName == null ? "" : displayName.trim();
    return db.users.stream()
        .map(Tenancy.UserWithSecret::user)
        .filter(u -> u.displayName().equalsIgnoreCase(wanted))
        .map(u -> key(u.email()))
        .findFirst();
  }

  @Override
  public List<Tenancy.Seat> seatsOf(UUID userId) {
    return findUserWithSecret(userId)
        .map(me -> seatsWithEmail(me.user().email()))
        .orElse(List.of())
        .stream()
        .map(Tenancy.UserWithSecret::user)
        .flatMap(
            u ->
                findTenant(u.tenantId()).stream()
                    .map(
                        t ->
                            new Tenancy.Seat(u.id(), t.id(), t.name(), t.status(), u.status())))
        .sorted(Comparator.comparing(Tenancy.Seat::tenantName))
        .toList();
  }

  /**
   * The text copies of a name this store keeps on records: audit entries, ticks and sign-offs.
   * The rest of the columns the MySQL side rewrites have no in-memory twin that carries a name.
   */
  @Override
  public void rewriteRecordedName(UUID userId, String oldName, String newName) {
    if (oldName == null || oldName.equals(newName)) {
      return;
    }
    java.util.Set<UUID> tenants =
        seatsOf(userId).stream().map(Tenancy.Seat::tenantId).collect(java.util.stream.Collectors.toSet());
    java.util.Set<UUID> projects =
        db.projects.stream()
            .filter(project -> tenants.contains(project.tenantId()))
            .map(project -> project.id())
            .collect(java.util.stream.Collectors.toSet());
    NameRewrites.apply(db, projects, oldName, newName);
    NameRewrites.applyToRequests(db, tenants, oldName, newName);
  }

  @Override
  public Optional<Tenancy.UserWithSecret> findUserWithSecret(UUID userId) {
    return db.users.stream().filter(u -> u.user().id().equals(userId)).findFirst();
  }

  @Override
  public Optional<Tenancy.User> findUser(UUID tenantId, UUID userId) {
    return db.users.stream()
        .map(Tenancy.UserWithSecret::user)
        .filter(u -> u.id().equals(userId) && u.tenantId().equals(tenantId))
        .findFirst();
  }

  @Override
  public List<Tenancy.User> findUsers(UUID tenantId) {
    return db.users.stream()
        .map(Tenancy.UserWithSecret::user)
        .filter(u -> u.tenantId().equals(tenantId))
        .toList();
  }

  /** Joins the account if the email has one: its name, password and flag win over the seat's. */
  @Override
  public void insertUser(Tenancy.UserWithSecret user) {
    Tenancy.User u = user.user();
    Optional<Tenancy.UserWithSecret> account = seatsWithEmail(u.email()).stream().findFirst();
    if (account.isEmpty()) {
      db.users.add(
          new Tenancy.UserWithSecret(
              new Tenancy.User(
                  u.id(), u.tenantId(), key(u.email()), u.displayName(), u.isSuperAdmin(),
                  u.status(), u.lastLoginAt(), u.createdAt()),
              user.passwordHash() == null ? "" : user.passwordHash(),
              user.inviteTokenHash(),
              user.inviteExpiresAt()));
      return;
    }
    Tenancy.UserWithSecret held = account.get();
    Tenancy.User a = held.user();
    db.users.add(
        new Tenancy.UserWithSecret(
            new Tenancy.User(
                u.id(), u.tenantId(), a.email(), a.displayName(), a.isSuperAdmin(),
                u.status(), a.lastLoginAt(), u.createdAt()),
            held.passwordHash(),
            user.inviteTokenHash(),
            user.inviteExpiresAt()));
  }

  @Override
  public void updateUser(Tenancy.User user) {
    String before =
        findUserWithSecret(user.id()).map(u -> u.user().email()).orElse(user.email());
    replaceUser(user.id(), existing -> new Tenancy.UserWithSecret(
        withStatus(existing.user(), user.status()), existing.passwordHash(),
        existing.inviteTokenHash(), existing.inviteExpiresAt()));
    UUID last = lastTenant.remove(key(before));
    if (last != null) {
      lastTenant.put(key(user.email()), last);
    }
    replaceAccount(before, existing -> {
      Tenancy.User u = existing.user();
      return new Tenancy.UserWithSecret(
          new Tenancy.User(
              u.id(), u.tenantId(), key(user.email()), user.displayName(), u.isSuperAdmin(),
              u.status(), u.lastLoginAt(), u.createdAt()),
          existing.passwordHash(), existing.inviteTokenHash(), existing.inviteExpiresAt());
    });
  }

  @Override
  public void updatePassword(UUID userId, String passwordHash) {
    findUserWithSecret(userId).ifPresent(me -> replaceAccount(me.user().email(), existing ->
        new Tenancy.UserWithSecret(
            existing.user(), passwordHash, existing.inviteTokenHash(), existing.inviteExpiresAt())));
  }

  @Override
  public void recordLogin(UUID userId, Instant at) {
    findUserWithSecret(userId).ifPresent(me -> {
      lastTenant.put(key(me.user().email()), me.user().tenantId());
      replaceAccount(me.user().email(), existing -> {
        Tenancy.User u = existing.user();
        return new Tenancy.UserWithSecret(
            new Tenancy.User(
                u.id(), u.tenantId(), u.email(), u.displayName(), u.isSuperAdmin(),
                u.status(), at, u.createdAt()),
            existing.passwordHash(), existing.inviteTokenHash(), existing.inviteExpiresAt());
      });
    });
  }

  @Override
  public Optional<Tenancy.UserWithSecret> findByInviteTokenHash(String tokenHash) {
    return db.users.stream()
        .filter(u -> tokenHash.equals(u.inviteTokenHash()))
        .findFirst();
  }

  @Override
  public void clearInviteToken(UUID userId) {
    replaceUser(userId, existing -> new Tenancy.UserWithSecret(
        existing.user(), existing.passwordHash(), null, null));
  }

  @Override
  public void setInviteToken(UUID userId, String tokenHash, java.time.Instant expiresAt) {
    replaceUser(userId, existing -> new Tenancy.UserWithSecret(
        existing.user(), existing.passwordHash(), tokenHash, expiresAt));
  }

  private static Tenancy.User withStatus(Tenancy.User u, Tenancy.UserStatus status) {
    return new Tenancy.User(
        u.id(), u.tenantId(), u.email(), u.displayName(), u.isSuperAdmin(), status,
        u.lastLoginAt(), u.createdAt());
  }

  private void replaceUser(
      UUID userId, java.util.function.UnaryOperator<Tenancy.UserWithSecret> change) {
    for (int i = 0; i < db.users.size(); i++) {
      if (db.users.get(i).user().id().equals(userId)) {
        db.users.set(i, change.apply(db.users.get(i)));
        return;
      }
    }
  }

  /** Applies an account-level change to every seat with this email. */
  private void replaceAccount(
      String email, java.util.function.UnaryOperator<Tenancy.UserWithSecret> change) {
    String wanted = key(email);
    for (int i = 0; i < db.users.size(); i++) {
      if (key(db.users.get(i).user().email()).equals(wanted)) {
        db.users.set(i, change.apply(db.users.get(i)));
      }
    }
  }

  // --- Roles -----------------------------------------------------------------

  @Override
  public List<Tenancy.Role> roles(UUID tenantId) {
    return db.roles.stream().filter(r -> r.tenantId().equals(tenantId)).toList();
  }

  @Override
  public Optional<Tenancy.Role> role(UUID tenantId, UUID roleId) {
    return db.roles.stream()
        .filter(r -> r.id().equals(roleId) && r.tenantId().equals(tenantId))
        .findFirst();
  }

  @Override
  public Optional<Tenancy.Role> roleByKey(UUID tenantId, String key) {
    return db.roles.stream()
        .filter(r -> r.tenantId().equals(tenantId) && r.key().equals(key))
        .findFirst();
  }

  @Override
  public void insertRole(Tenancy.Role role) {
    db.roles.add(role);
  }

  /**
   * Replaces a role's permissions and nothing else.
   *
   * <p>Through {@link #replaceRole}, like its two neighbours. It used to have its own copy of
   * that loop and build the role with the eight-argument constructor, which defaults
   * {@code archivedAt} to null — so changing a hidden role's permissions un-hid it, while the
   * MySQL store, which updates the one column, did not. Two stores that disagree about what a
   * write does are worse than one that is simply wrong: the tests run against this one and
   * production runs against the other.
   */
  @Override
  public void updateRolePermissions(UUID roleId, Set<PermissionKey> permissions) {
    replaceRole(
        roleId,
        role ->
            new Tenancy.Role(
                role.id(), role.tenantId(), role.key(), role.name(), role.note(),
                role.description(), role.isSystem(), Set.copyOf(permissions), role.archivedAt()));
  }

  @Override
  public void updateRoleDetails(UUID roleId, String name, String note, String description) {
    replaceRole(
        roleId,
        role ->
            new Tenancy.Role(
                role.id(), role.tenantId(), role.key(), name, note, description,
                role.isSystem(), role.permissions(), role.archivedAt()));
  }

  @Override
  public void setRoleArchived(UUID roleId, java.time.Instant archivedAt) {
    replaceRole(
        roleId,
        role ->
            new Tenancy.Role(
                role.id(), role.tenantId(), role.key(), role.name(), role.note(),
                role.description(), role.isSystem(), role.permissions(), archivedAt));
  }

  private void replaceRole(UUID roleId, java.util.function.UnaryOperator<Tenancy.Role> change) {
    for (int i = 0; i < db.roles.size(); i++) {
      if (db.roles.get(i).id().equals(roleId)) {
        db.roles.set(i, change.apply(db.roles.get(i)));
        return;
      }
    }
  }

  // --- Memberships -----------------------------------------------------------

  @Override
  public List<Tenancy.Membership> memberships(UUID tenantId) {
    return db.memberships.stream().filter(m -> m.tenantId().equals(tenantId)).toList();
  }

  @Override
  public List<Tenancy.Membership> membershipsOf(UUID userId) {
    return db.memberships.stream().filter(m -> m.userId().equals(userId)).toList();
  }

  @Override
  public Optional<Tenancy.Membership> membership(UUID tenantId, UUID membershipId) {
    return db.memberships.stream()
        .filter(m -> m.id().equals(membershipId) && m.tenantId().equals(tenantId))
        .findFirst();
  }

  @Override
  public void insertMembership(Tenancy.Membership membership) {
    db.memberships.add(membership);
  }

  @Override
  public void updateMembershipRole(UUID membershipId, UUID roleId) {
    for (int i = 0; i < db.memberships.size(); i++) {
      Tenancy.Membership membership = db.memberships.get(i);
      if (membership.id().equals(membershipId)) {
        db.memberships.set(
            i,
            new Tenancy.Membership(
                membership.id(), membership.tenantId(), membership.userId(),
                membership.projectId(), roleId, membership.createdAt()));
        return;
      }
    }
  }

  @Override
  public void deleteMembership(UUID membershipId) {
    db.memberships.removeIf(m -> m.id().equals(membershipId));
  }

  // --- Invitations -----------------------------------------------------------

  @Override
  public List<Tenancy.Invitation> invitations(UUID tenantId) {
    return db.invitations.stream().filter(i -> i.tenantId().equals(tenantId)).toList();
  }

  @Override
  public void insertInvitation(Tenancy.Invitation invitation) {
    db.invitations.add(invitation);
  }

  @Override
  public void markInvitationAccepted(UUID invitationId, Instant at) {
    for (int i = 0; i < db.invitations.size(); i++) {
      Tenancy.Invitation invitation = db.invitations.get(i);
      if (invitation.id().equals(invitationId)) {
        db.invitations.set(
            i,
            new Tenancy.Invitation(
                invitation.id(), invitation.tenantId(), invitation.email(),
                invitation.displayName(), invitation.roleId(), invitation.projectId(),
                invitation.invitedBy(), invitation.invitedAt(), at));
        return;
      }
    }
  }

  @Override
  public Optional<Tenancy.Invitation> findPendingInvitation(UUID tenantId, String email) {
    return db.invitations.stream()
        .filter(i -> i.tenantId().equals(tenantId))
        .filter(i -> i.email().equalsIgnoreCase(email))
        .filter(i -> i.acceptedAt() == null)
        .findFirst();
  }
}
