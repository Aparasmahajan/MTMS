package io.mtms.infrastructure.persistence.jdbc;

import io.mtms.application.port.AccessData;
import io.mtms.application.port.AccessRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Tenancy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Organisations, people, roles and memberships, on MySQL. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "mysql")
public class JdbcAccessRepository implements AccessRepository {

  private final Db jdbc;

  public JdbcAccessRepository(JdbcTemplate jdbc) {
    this.jdbc = new Db(jdbc);
  }

  @Override
  public AccessData load(UUID tenantId) {
    return new AccessData(
        roles(tenantId), findUsers(tenantId), memberships(tenantId), invitations(tenantId));
  }

  // --- Tenants ---------------------------------------------------------------

  @Override
  public Optional<Tenancy.Tenant> findTenant(UUID tenantId) {
    return jdbc.query("SELECT * FROM tenants WHERE id = ?", Rows.TENANT, tenantId).stream()
        .findFirst();
  }

  @Override
  public List<Tenancy.Tenant> findAllTenants() {
    return jdbc.query("SELECT * FROM tenants ORDER BY created_at", Rows.TENANT);
  }

  @Override
  public void insertTenant(Tenancy.Tenant tenant) {
    jdbc.update(
        "INSERT INTO tenants (id, name, slug, status, created_at) VALUES (?, ?, ?, ?, ?)",
        tenant.id(), tenant.name(), tenant.slug(),
        tenant.status().name().toLowerCase(), Sql.timestamp(tenant.createdAt()));
  }

  @Override
  public void updateTenantStatus(UUID tenantId, Tenancy.TenantStatus status) {
    jdbc.update(
        "UPDATE tenants SET status = ? WHERE id = ?", status.name().toLowerCase(), tenantId);
  }

  // --- Users -----------------------------------------------------------------

  /**
   * A seat with its account's details folded in, under the column names {@link Rows#USER} and
   * {@link Rows#USER_WITH_SECRET} read. The person's fields come from the account, never from the
   * copies kept on {@code users}.
   */
  private static final String SEAT =
      """
      SELECT u.id, u.tenant_id, a.email, a.display_name, a.is_super_admin, u.status,
             a.password_hash, u.invite_token_hash, u.invite_expires_at, a.last_login_at,
             u.created_at
        FROM users u
        JOIN accounts a ON a.id = u.account_id
      """;

  /**
   * By email, across every organisation, the one the account was last in first.
   *
   * <p>Case-insensitive, because an address is, and a person who capitalised their name on
   * Tuesday should still get in on Wednesday. Emails are stored lower-cased.
   */
  @Override
  public List<Tenancy.UserWithSecret> findByEmail(String email) {
    return jdbc.query(
        SEAT
            + " WHERE a.email = LOWER(TRIM(?))"
            + " ORDER BY (u.tenant_id <=> a.last_tenant_id) DESC, u.created_at",
        Rows.USER_WITH_SECRET,
        email);
  }

  @Override
  public Optional<Tenancy.Account> findAccount(String email) {
    return jdbc.query(
            """
            SELECT email, display_name, password_hash <> '' AS has_password, is_super_admin
              FROM accounts WHERE email = LOWER(TRIM(?))
            """,
            (rs, n) ->
                new Tenancy.Account(
                    rs.getString("email"),
                    rs.getString("display_name"),
                    rs.getBoolean("has_password"),
                    rs.getBoolean("is_super_admin")),
            email)
        .stream()
        .findFirst();
  }

  @Override
  public Optional<String> emailOfAccountNamed(String displayName) {
    return jdbc.query(
            "SELECT email FROM accounts WHERE LOWER(display_name) = LOWER(TRIM(?)) LIMIT 1",
            (rs, n) -> rs.getString("email"),
            displayName)
        .stream()
        .findFirst();
  }

  @Override
  public List<Tenancy.Seat> seatsOf(UUID userId) {
    return jdbc.query(
        """
        SELECT u.id, u.tenant_id, t.name AS tenant_name, t.status AS tenant_status, u.status
          FROM users me
          JOIN users u ON u.account_id = me.account_id
          JOIN tenants t ON t.id = u.tenant_id
         WHERE me.id = ?
         ORDER BY t.name
        """,
        (rs, n) ->
            new Tenancy.Seat(
                Sql.uuid(rs, "id"),
                Sql.uuid(rs, "tenant_id"),
                rs.getString("tenant_name"),
                Tenancy.TenantStatus.valueOf(rs.getString("tenant_status").toUpperCase()),
                Tenancy.UserStatus.valueOf(rs.getString("status").toUpperCase())),
        userId);
  }

  /**
   * Every column that keeps a person's name as text, per organisation the account is seated in.
   *
   * <p>Left alone: {@code domain_events.actor}, an append-only feed for other systems, and the
   * platform log, which records what an operator did under the name they had then.
   */
  @Override
  public void rewriteRecordedName(UUID userId, String oldName, String newName) {
    if (oldName == null || oldName.equals(newName)) {
      return;
    }
    List<String> tenants =
        jdbc.query(
            """
            SELECT u.tenant_id FROM users me JOIN users u ON u.account_id = me.account_id
             WHERE me.id = ?
            """,
            (rs, n) -> rs.getString("tenant_id"),
            userId);
    String inProjects = " IN (SELECT id FROM projects WHERE tenant_id = ?)";
    for (String tenant : tenants) {
      jdbc.update(
          "UPDATE invitations SET invited_by = ? WHERE tenant_id = ? AND invited_by = ?",
          newName, tenant, oldName);
      jdbc.update(
          "UPDATE resource_requests SET raised_by = ? WHERE tenant_id = ? AND raised_by = ?",
          newName, tenant, oldName);
      jdbc.update(
          "UPDATE resource_requests SET status_by = ? WHERE tenant_id = ? AND status_by = ?",
          newName, tenant, oldName);
      jdbc.update(
          """
          UPDATE resource_request_comments c JOIN resource_requests r ON r.id = c.request_id
             SET c.author = ? WHERE r.tenant_id = ? AND c.author = ?
          """,
          newName, tenant, oldName);
      jdbc.update(
          "UPDATE allocations SET set_by = ? WHERE tenant_id = ? AND set_by = ?",
          newName, tenant, oldName);
      for (String[] column :
          new String[][] {
            {"sub_modules", "fni_closed_by"},
            {"audit_entries", "who"},
            {"drift_observations", "reported_by"},
            {"drift_promotions", "promoted_by"},
            {"work_settings", "updated_by"},
            {"leave_entries", "created_by"},
            {"process_progress", "done_by"},
            {"process_progress", "updated_by"},
            {"ticket_settings", "updated_by"},
            {"ticket_events", "by_name"},
          }) {
        jdbc.update(
            "UPDATE " + column[0] + " SET " + column[1] + " = ? WHERE " + column[1] + " = ?"
                + " AND project_id" + inProjects,
            newName, oldName, tenant);
      }
      jdbc.update(
          """
          UPDATE cells c
            JOIN sub_modules s ON s.id = c.sub_module_id
            JOIN projects p ON p.id = s.project_id
             SET c.changed_by = ?
           WHERE c.changed_by = ? AND p.tenant_id = ?
          """,
          newName, oldName, tenant);
    }
  }

  @Override
  public Optional<Tenancy.UserWithSecret> findUserWithSecret(UUID userId) {
    return jdbc.query(SEAT + " WHERE u.id = ?", Rows.USER_WITH_SECRET, userId).stream()
        .findFirst();
  }

  @Override
  public Optional<Tenancy.User> findUser(UUID tenantId, UUID userId) {
    return jdbc
        .query(SEAT + " WHERE u.id = ? AND u.tenant_id = ?", Rows.USER, userId, tenantId)
        .stream()
        .findFirst();
  }

  @Override
  public List<Tenancy.User> findUsers(UUID tenantId) {
    return jdbc.query(
        SEAT + " WHERE u.tenant_id = ? ORDER BY a.display_name", Rows.USER, tenantId);
  }

  @Override
  public void insertUser(Tenancy.UserWithSecret user) {
    Tenancy.User u = user.user();
    String email = u.email().trim().toLowerCase(java.util.Locale.ROOT);

    // Insert-then-read, so two invitations of one new address at the same moment share an
    // account rather than one of them failing on the unique email.
    jdbc.update(
        """
        INSERT INTO accounts (id, email, display_name, password_hash, is_super_admin,
                              last_login_at, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?)
        ON DUPLICATE KEY UPDATE id = id
        """,
        UUID.randomUUID(), email, u.displayName(),
        user.passwordHash() == null ? "" : user.passwordHash(), u.isSuperAdmin(),
        Sql.timestamp(u.lastLoginAt()), Sql.timestamp(u.createdAt()));

    String[] account =
        jdbc.query(
                "SELECT id, display_name FROM accounts WHERE email = ?",
                (rs, n) -> new String[] {rs.getString("id"), rs.getString("display_name")},
                email)
            .get(0);

    jdbc.update(
        """
        INSERT INTO users (id, tenant_id, account_id, email, display_name, status,
                           invite_token_hash, invite_expires_at, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        u.id(), u.tenantId(), account[0], email, account[1],
        u.status().name().toLowerCase(), user.inviteTokenHash(),
        Sql.timestamp(user.inviteExpiresAt()), Sql.timestamp(u.createdAt()));
  }

  /** The seat's status, and the account's name and email on every seat it holds. */
  @Override
  public void updateUser(Tenancy.User user) {
    String email = user.email().trim().toLowerCase(java.util.Locale.ROOT);
    jdbc.update(
        "UPDATE users SET status = ? WHERE id = ?",
        user.status().name().toLowerCase(), user.id());
    String accountId =
        jdbc.queryForObject("SELECT account_id FROM users WHERE id = ?", String.class, user.id());
    jdbc.update(
        "UPDATE accounts SET display_name = ?, email = ? WHERE id = ?",
        user.displayName(), email, accountId);
    jdbc.update(
        "UPDATE users SET display_name = ?, email = ? WHERE account_id = ?",
        user.displayName(), email, accountId);
  }

  @Override
  public void updatePassword(UUID userId, String passwordHash) {
    jdbc.update(
        "UPDATE accounts SET password_hash = ?"
            + " WHERE id = (SELECT account_id FROM users WHERE id = ?)",
        passwordHash, userId);
  }

  @Override
  public void recordLogin(UUID userId, Instant at) {
    jdbc.update(
        """
        UPDATE accounts a JOIN users u ON u.account_id = a.id
           SET a.last_login_at = ?, a.last_tenant_id = u.tenant_id
         WHERE u.id = ?
        """,
        Sql.timestamp(at), userId);
  }

  @Override
  public Optional<Tenancy.UserWithSecret> findByInviteTokenHash(String tokenHash) {
    return jdbc
        .query(SEAT + " WHERE u.invite_token_hash = ?", Rows.USER_WITH_SECRET, tokenHash)
        .stream()
        .findFirst();
  }

  @Override
  public void clearInviteToken(UUID userId) {
    jdbc.update(
        "UPDATE users SET invite_token_hash = NULL, invite_expires_at = NULL WHERE id = ?", userId);
  }

  @Override
  public void setInviteToken(UUID userId, String tokenHash, java.time.Instant expiresAt) {
    // Replaces whatever was there. The previous link stops working the moment this lands, which
    // is the point: a reissue exists because the old one was lost, and two live links to one
    // account would be a second way in that nobody is tracking.
    jdbc.update(
        "UPDATE users SET invite_token_hash = ?, invite_expires_at = ? WHERE id = ?",
        tokenHash,
        Sql.timestamp(expiresAt),
        userId);
  }

  // --- Roles -----------------------------------------------------------------

  @Override
  public List<Tenancy.Role> roles(UUID tenantId) {
    return jdbc.query("SELECT * FROM roles WHERE tenant_id = ? ORDER BY `key`", Rows.ROLE, tenantId);
  }

  @Override
  public Optional<Tenancy.Role> role(UUID tenantId, UUID roleId) {
    return jdbc
        .query("SELECT * FROM roles WHERE id = ? AND tenant_id = ?", Rows.ROLE, roleId, tenantId)
        .stream()
        .findFirst();
  }

  @Override
  public Optional<Tenancy.Role> roleByKey(UUID tenantId, String key) {
    return jdbc
        .query("SELECT * FROM roles WHERE tenant_id = ? AND `key` = ?", Rows.ROLE, tenantId, key)
        .stream()
        .findFirst();
  }

  @Override
  public void insertRole(Tenancy.Role role) {
    jdbc.update(
        connection -> {
          var statement =
              connection.prepareStatement(
                  """
                  INSERT INTO roles (id, tenant_id, `key`, name, note, description, is_system, permissions)
                  VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                  """);
          statement.setString(1, Sql.id(role.id()));
          statement.setString(2, Sql.id(role.tenantId()));
          statement.setString(3, role.key());
          statement.setString(4, role.name());
          statement.setString(5, role.note());
          statement.setString(6, role.description());
          statement.setBoolean(7, role.isSystem());
          statement.setString(8, Sql.jsonArray(wire(role.permissions())));
          return statement;
        });
  }

  @Override
  public void updateRolePermissions(UUID roleId, Set<PermissionKey> permissions) {
    jdbc.update(
        connection -> {
          var statement =
              connection.prepareStatement("UPDATE roles SET permissions = ? WHERE id = ?");
          statement.setString(1, Sql.jsonArray(wire(permissions)));
          statement.setString(2, Sql.id(roleId));
          return statement;
        });
  }

  @Override
  public void updateRoleDetails(UUID roleId, String name, String note, String description) {
    jdbc.update(
        "UPDATE roles SET name = ?, note = ?, description = ? WHERE id = ?",
        name, note, description, roleId);
  }

  @Override
  public void setRoleArchived(UUID roleId, java.time.Instant archivedAt) {
    jdbc.update(
        "UPDATE roles SET archived_at = ? WHERE id = ?", Sql.timestamp(archivedAt), roleId);
  }

  private static List<String> wire(Set<PermissionKey> permissions) {
    return permissions.stream().map(PermissionKey::wire).toList();
  }

  // --- Memberships -----------------------------------------------------------

  @Override
  public List<Tenancy.Membership> memberships(UUID tenantId) {
    return jdbc.query("SELECT * FROM memberships WHERE tenant_id = ?", Rows.MEMBERSHIP, tenantId);
  }

  @Override
  public List<Tenancy.Membership> membershipsOf(UUID userId) {
    return jdbc.query("SELECT * FROM memberships WHERE user_id = ?", Rows.MEMBERSHIP, userId);
  }

  @Override
  public Optional<Tenancy.Membership> membership(UUID tenantId, UUID membershipId) {
    return jdbc
        .query(
            "SELECT * FROM memberships WHERE id = ? AND tenant_id = ?",
            Rows.MEMBERSHIP,
            membershipId,
            tenantId)
        .stream()
        .findFirst();
  }

  @Override
  public void insertMembership(Tenancy.Membership membership) {
    jdbc.update(
        """
        INSERT INTO memberships (id, tenant_id, user_id, project_id, role_id, created_at)
        VALUES (?, ?, ?, ?, ?, ?)
        """,
        membership.id(), membership.tenantId(), membership.userId(), membership.projectId(),
        membership.roleId(), Sql.timestamp(membership.createdAt()));
  }

  @Override
  public void updateMembershipRole(UUID membershipId, UUID roleId) {
    jdbc.update("UPDATE memberships SET role_id = ? WHERE id = ?", roleId, membershipId);
  }

  @Override
  public void deleteMembership(UUID membershipId) {
    jdbc.update("DELETE FROM memberships WHERE id = ?", membershipId);
  }

  // --- Invitations -----------------------------------------------------------

  @Override
  public List<Tenancy.Invitation> invitations(UUID tenantId) {
    return jdbc.query(
        "SELECT * FROM invitations WHERE tenant_id = ? ORDER BY invited_at DESC",
        Rows.INVITATION,
        tenantId);
  }

  @Override
  public void insertInvitation(Tenancy.Invitation invitation) {
    jdbc.update(
        """
        INSERT INTO invitations (id, tenant_id, email, display_name, role_id, project_id,
                                 invited_by, invited_at, accepted_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        invitation.id(), invitation.tenantId(), invitation.email(), invitation.displayName(),
        invitation.roleId(), invitation.projectId(), invitation.invitedBy(),
        Sql.timestamp(invitation.invitedAt()), Sql.timestamp(invitation.acceptedAt()));
  }

  @Override
  public void markInvitationAccepted(UUID invitationId, Instant at) {
    jdbc.update(
        "UPDATE invitations SET accepted_at = ? WHERE id = ?", Sql.timestamp(at), invitationId);
  }

  @Override
  public Optional<Tenancy.Invitation> findPendingInvitation(UUID tenantId, String email) {
    return jdbc
        .query(
            """
            SELECT * FROM invitations
             WHERE tenant_id = ? AND lower(email) = lower(?) AND accepted_at IS NULL
             ORDER BY invited_at DESC
             LIMIT 1
            """,
            Rows.INVITATION,
            tenantId,
            email)
        .stream()
        .findFirst();
  }
}
