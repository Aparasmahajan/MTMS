package io.mtms.domain.model;

import io.mtms.domain.PermissionKey;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Organisations and the people in them.
 *
 * <p>A port of the tenancy section of {@code lib/shared/domain.ts}, whose shape follows TMS
 * {@code packages/shared/src/domain.ts} deliberately — a membership row means the same thing in
 * both applications, so the Access screen and its rules did not have to be invented twice.
 *
 * <p>Grouped as nested records because they are read together and never apart: resolving what
 * one person may do touches every type in this file and nothing outside it.
 */
public final class Tenancy {

  private Tenancy() {}

  public enum TenantStatus {
    ACTIVE,
    SUSPENDED
  }

  public enum UserStatus {
    INVITED,
    ACTIVE,
    DEACTIVATED
  }

  public record Tenant(UUID id, String name, String slug, TenantStatus status, Instant createdAt) {}

  /**
   * A person's seat in one organisation.
   *
   * <p>The person is the account behind it: one per email, across every organisation (V11).
   * Email, name, super-admin flag and last sign-in are the account's, and are the same on every
   * seat the account holds. {@code status} and the invitation are the seat's own — somebody can be
   * active in one organisation and deactivated in another.
   *
   * @param isSuperAdmin platform level, above tenancy, and deliberately <em>not</em> a
   *     {@link PermissionKey}. See the note on that enum: a permission an organisation's own
   *     admin can grant is a permission they can grant themselves.
   */
  public record User(
      UUID id,
      UUID tenantId,
      String email,
      String displayName,
      boolean isSuperAdmin,
      UserStatus status,
      Instant lastLoginAt,
      Instant createdAt) {}

  /**
   * The person behind every seat with this email.
   *
   * @param hasPassword false until they first accept an invitation. An invitation to an account
   *     that has one asks for it rather than replacing it.
   */
  public record Account(String email, String displayName, boolean hasPassword, boolean isSuperAdmin) {}

  /** One of the organisations an account is seated in, as the organisation switcher lists it. */
  public record Seat(
      UUID userId, UUID tenantId, String tenantName, TenantStatus tenantStatus, UserStatus status) {

    /** Somewhere this person can actually work right now. */
    public boolean isOpen(boolean superAdmin) {
      return status == UserStatus.ACTIVE && (superAdmin || tenantStatus == TenantStatus.ACTIVE);
    }
  }

  /**
   * The credential half of a user. Never leaves the service — there is no DTO that carries it
   * and no projection that reads it.
   *
   * @param inviteTokenHash the sha256 of a single-use invitation token. The token itself is
   *     never stored, so a leaked database cannot be used to accept outstanding invitations.
   */
  public record UserWithSecret(
      User user, String passwordHash, String inviteTokenHash, Instant inviteExpiresAt) {}

  /**
   * A named set of permissions, per organisation and editable.
   *
   * @param isSystem seeded roles are marked so the Access screen can refuse to delete the last
   *     admin role. It does not make them read-only.
   */
  /**
   * @param isSystem the role shipped with the organisation. It marks where the role came from
   *     and nothing else — an admin may still edit its permissions, because a permission an
   *     organisation's own admin can grant is one they can grant themselves anyway.
   * @param archivedAt hidden from every picker: owner lists, the "who may tick this step"
   *     dropdown, the member role selector. Never deleted, because memberships, step gates and
   *     owner rows point at it, and removing it would rewrite history to say the access never
   *     existed.
   */
  public record Role(
      UUID id,
      UUID tenantId,
      String key,
      String name,
      String note,
      String description,
      boolean isSystem,
      Set<PermissionKey> permissions,
      Instant archivedAt) {

    /** A live role — what everything before hideable roles constructed. */
    public Role(
        UUID id,
        UUID tenantId,
        String key,
        String name,
        String note,
        String description,
        boolean isSystem,
        Set<PermissionKey> permissions) {
      this(id, tenantId, key, name, note, description, isSystem, permissions, null);
    }

    public boolean isHidden() {
      return archivedAt != null;
    }
  }

  /**
   * One person's access, either to a single project or to the whole organisation.
   *
   * @param projectId {@code null} means organisation-wide. See {@code
   *     Permissions.resolveEffectiveAccess} for what that does to resolution.
   */
  public record Membership(
      UUID id, UUID tenantId, UUID userId, UUID projectId, UUID roleId, Instant createdAt) {}

  /**
   * An outstanding invitation. Accepting one sets the password and activates the user; the
   * membership it implies is created at the same moment, in the same transaction.
   */
  public record Invitation(
      UUID id,
      UUID tenantId,
      String email,
      String displayName,
      UUID roleId,
      UUID projectId,
      String invitedBy,
      Instant invitedAt,
      Instant acceptedAt) {}

  /**
   * A refresh token, stored as a hash so a leaked store cannot be replayed.
   *
   * <p>Rotation: using one revokes it and issues a successor in the same family. If a token
   * that has already been used comes back, the entire family is revoked — that is the signature
   * of a stolen token being replayed alongside the legitimate one, and the safe response is to
   * end every session descended from that login rather than guess which holder is the thief.
   *
   * @param familyId one login, one family.
   * @param usedAt set when this token was exchanged, which is what makes a replay detectable.
   */
  public record RefreshToken(
      UUID id,
      String tokenHash,
      UUID userId,
      UUID tenantId,
      UUID familyId,
      Instant issuedAt,
      Instant expiresAt,
      Instant revokedAt,
      Instant usedAt) {

    public boolean isSpent() {
      return usedAt != null;
    }

    public boolean isRevoked() {
      return revokedAt != null;
    }

    public boolean isExpiredAt(Instant now) {
      return expiresAt.isBefore(now);
    }

    /** Usable exactly once, and only while it is none of the three. */
    public boolean isUsableAt(Instant now) {
      return !isSpent() && !isRevoked() && !isExpiredAt(now);
    }
  }

  /** Platform-level roles a new organisation is seeded with, in display order. */
  public static List<String> seededRoleKeys() {
    return List.of("admin", "subadmin", "release", "devops", "dev", "qa", "viewer");
  }
}
