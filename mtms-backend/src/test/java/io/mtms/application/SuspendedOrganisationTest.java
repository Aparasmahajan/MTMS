package io.mtms.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Tenancy;
import io.mtms.infrastructure.persistence.memory.InMemoryAccessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryDatabase;
import io.mtms.infrastructure.persistence.memory.InMemoryDiscussionRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryOwnerRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProjectRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryStepRepository;
import io.mtms.infrastructure.persistence.memory.InMemorySupportRepositories;
import io.mtms.infrastructure.security.JwtAccessTokenIssuer;
import io.mtms.infrastructure.security.ScryptPasswordHasher;
import io.mtms.infrastructure.security.SecurityProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Suspending an organisation used to change nothing. Now it shuts every way in. */
@DisplayName("a suspended organisation")
class SuspendedOrganisationTest {

  private static final String PASSWORD = "correct horse battery";

  private final ScryptPasswordHasher passwords = new ScryptPasswordHasher();

  private InMemoryAccessRepository access;
  private AuthenticationService auth;
  private ActorFactory actors;
  private UUID tenantId;
  private UUID userId;
  private UUID superAdminId;

  @BeforeEach
  void setUp() {
    InMemoryDatabase db = new InMemoryDatabase();
    access = new InMemoryAccessRepository(db);
    InMemoryProjectRepository projects =
        new InMemoryProjectRepository(
            db,
            new InMemoryStepRepository(db),
            new InMemoryOwnerRepository(db),
            new InMemoryDiscussionRepository(db));

    auth =
        new AuthenticationService(
            access,
            new InMemorySupportRepositories.Sessions(db),
            passwords,
            new JwtAccessTokenIssuer(
                new SecurityProperties(
                    "test-secret-test-secret-test-secret-0123", null, null, false, 300)),
            Duration.ofDays(30));
    actors = new ActorFactory(access, projects);

    tenantId = UUID.randomUUID();
    access.insertTenant(
        new Tenancy.Tenant(
            tenantId, "Acme", "acme", Tenancy.TenantStatus.ACTIVE, Instant.now()));

    UUID projectId = UUID.randomUUID();
    projects.insert(
        new Projects.Project(projectId, tenantId, "P", "P", "", true, false, Instant.now()));
    UUID roleId = UUID.randomUUID();
    access.insertRole(
        new Tenancy.Role(
            roleId, tenantId, "viewer", "Viewer", "", "", true,
            Set.of(io.mtms.domain.PermissionKey.PROJECT_VIEW)));

    userId = user("ritu@acme.io", false);
    superAdminId = user("root@acme.io", true);
    access.insertMembership(
        new Tenancy.Membership(UUID.randomUUID(), tenantId, userId, null, roleId, Instant.now()));
  }

  private UUID user(String email, boolean superAdmin) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(
                id, tenantId, email, email, superAdmin, Tenancy.UserStatus.ACTIVE, null,
                Instant.now()),
            passwords.hash(PASSWORD),
            null,
            null));
    return id;
  }

  private void suspend() {
    access.updateTenantStatus(tenantId, Tenancy.TenantStatus.SUSPENDED);
  }

  private static void assertRefused(Runnable call) {
    ServiceException refused = assertThrows(ServiceException.class, call::run);
    assertEquals(ServiceException.Code.UNAUTHENTICATED, refused.code());
    assertEquals(SuspendedOrganisations.MESSAGE, refused.getMessage());
  }

  @Test
  @DisplayName("refuses sign-in")
  void refusesLogin() {
    suspend();
    assertRefused(() -> auth.login("ritu@acme.io", PASSWORD));
  }

  @Test
  @DisplayName("refuses a refresh of a session started before the suspension")
  void refusesRefresh() {
    AuthenticationService.Session session = auth.login("ritu@acme.io", PASSWORD);
    suspend();
    assertRefused(() -> auth.refresh(session.refreshToken()));
  }

  @Test
  @DisplayName("leaves the session usable once the suspension is lifted")
  void refreshWorksAfterRestore() {
    AuthenticationService.Session session = auth.login("ritu@acme.io", PASSWORD);
    suspend();
    assertRefused(() -> auth.refresh(session.refreshToken()));
    access.updateTenantStatus(tenantId, Tenancy.TenantStatus.ACTIVE);
    assertNotNull(auth.refresh(session.refreshToken()).accessToken());
  }

  @Test
  @DisplayName("refuses the next request of somebody already signed in")
  void refusesTheNextRequest() {
    actors.build(userId, tenantId, null);
    suspend();
    assertRefused(() -> actors.build(userId, tenantId, null));
  }

  @Test
  @DisplayName("still lets a platform super admin in, so the suspension can be lifted")
  void superAdminExempt() {
    suspend();
    assertNotNull(auth.login("root@acme.io", PASSWORD).accessToken());
    assertNotNull(actors.build(superAdminId, tenantId, null));
  }
}
