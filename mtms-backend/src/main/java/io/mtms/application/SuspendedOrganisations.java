package io.mtms.application;

import io.mtms.application.port.AccessRepository;
import io.mtms.domain.model.Tenancy;
import java.util.UUID;

/**
 * The one rule a suspended organisation needs: nobody in it gets in.
 *
 * <p>Suspending used to write a status and an audit row and change nothing else, so people in a
 * suspended organisation went on signing in and editing. It is checked at every way in: sign-in,
 * token refresh, accepting an invitation, and building the actor for each request. The last one
 * is what makes suspension take effect on the next click, rather than when somebody's access
 * token expires.
 *
 * <p>A platform super admin is exempt. The console that lifts a suspension is reached by signing
 * in, and a super admin whose own organisation had been suspended by another would otherwise have
 * no way back to it.
 */
public final class SuspendedOrganisations {

  public static final String MESSAGE =
      "This organisation has been suspended. Contact your platform administrator.";

  private SuspendedOrganisations() {}

  public static boolean isSuspended(AccessRepository access, UUID tenantId) {
    return access
        .findTenant(tenantId)
        .map(tenant -> tenant.status() == Tenancy.TenantStatus.SUSPENDED)
        .orElse(false);
  }

  /** Throws for a member of a suspended organisation who is not a super admin. */
  public static void refuse(AccessRepository access, Tenancy.User user) {
    if (!user.isSuperAdmin() && isSuspended(access, user.tenantId())) {
      throw new ServiceException(ServiceException.Code.UNAUTHENTICATED, MESSAGE);
    }
  }
}
