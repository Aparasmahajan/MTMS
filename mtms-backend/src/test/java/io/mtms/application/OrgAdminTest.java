package io.mtms.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.MtmsProperties;
import io.mtms.application.usecase.AccessUseCases;
import io.mtms.application.usecase.MutationSupport;
import io.mtms.application.usecase.NotificationUseCases;
import io.mtms.application.usecase.PlatformUseCases;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.Permissions;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.view.PlatformView;
import io.mtms.infrastructure.mail.LoggingMailer;
import io.mtms.infrastructure.notify.LoggingNotifier;
import io.mtms.infrastructure.persistence.memory.InMemoryAccessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryDatabase;
import io.mtms.infrastructure.persistence.memory.InMemoryDiscussionRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryNotificationRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryOwnerRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProjectRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryStepRepository;
import io.mtms.infrastructure.persistence.memory.InMemorySupportRepositories;
import io.mtms.infrastructure.security.ScryptPasswordHasher;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The Org admin and the super admin's oversight (Phase 5, step 2).
 *
 * <p>Acme has the seeded roles, an Admin (Anand), an Org admin (Olga) and a Developer (Dev) on
 * one of its two projects. Actors are built by {@link ActorFactory}, as in a real request, so the
 * permissions under test are the ones the roles really add up to.
 */
@DisplayName("the Org admin and the super admin's oversight")
class OrgAdminTest {

  private final ScryptPasswordHasher passwords = new ScryptPasswordHasher();

  private InMemoryAccessRepository access;
  private ActorFactory actors;
  private AccessUseCases accessUseCases;
  private PlatformUseCases platform;

  private final UUID acme = UUID.randomUUID();
  private final UUID other = UUID.randomUUID();
  private final UUID alpha = UUID.randomUUID();
  private final UUID beta = UUID.randomUUID();
  private final UUID otherProject = UUID.randomUUID();
  private final Map<String, UUID> roles = new HashMap<>();

  private UUID anand;
  private UUID olga;
  private UUID dev;
  private UUID sam;
  private UUID superAdmin;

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
    InMemorySupportRepositories.AuditEntries audit = new InMemorySupportRepositories.AuditEntries(db);
    MutationSupport support =
        new MutationSupport(audit, new InMemorySupportRepositories.Outbox(db), projects);
    MtmsProperties properties =
        new MtmsProperties("https://tms.internal/browse", "http://localhost:6010");

    actors = new ActorFactory(access, projects);
    accessUseCases =
        new AccessUseCases(
            access,
            passwords,
            new LoggingMailer(),
            support,
            new NotificationUseCases(
                new InMemoryNotificationRepository(db), access, new LoggingNotifier()),
            properties);
    platform =
        new PlatformUseCases(
            access, projects, audit, passwords, new LoggingMailer(), properties, support);

    access.insertTenant(
        new Tenancy.Tenant(acme, "Acme", "acme", Tenancy.TenantStatus.ACTIVE, Instant.now()));
    access.insertTenant(
        new Tenancy.Tenant(other, "Other", "other", Tenancy.TenantStatus.ACTIVE, Instant.now()));
    projects.insert(new Projects.Project(alpha, acme, "ALPHA", "Alpha", "", true, false, Instant.now()));
    projects.insert(new Projects.Project(beta, acme, "BETA", "Beta", "", true, false, Instant.now()));
    projects.insert(
        new Projects.Project(otherProject, other, "OTHER", "Other", "", true, false, Instant.now()));

    for (Permissions.SeededRole seeded : Permissions.SEEDED_ROLES) {
      UUID id = UUID.randomUUID();
      roles.put(seeded.key(), id);
      access.insertRole(
          new Tenancy.Role(
              id, acme, seeded.key(), seeded.name(), "", "", true, seeded.permissions()));
      access.insertRole(
          new Tenancy.Role(
              UUID.randomUUID(), other, seeded.key(), seeded.name(), "", "", true,
              seeded.permissions()));
    }

    anand = seat(acme, "anand@acme.io", "Anand", false);
    olga = seat(acme, "olga@acme.io", "Olga", false);
    dev = seat(acme, "dev@acme.io", "Dev", false);
    sam = seat(acme, "sam@acme.io", "Sam", false);
    superAdmin = seat(other, "root@platform.io", "Root", true);

    grant(acme, anand, null, "admin");
    grant(acme, olga, null, "orgadmin");
    grant(acme, dev, alpha, "dev");
  }

  private UUID seat(UUID tenant, String email, String name, boolean isSuper) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(
                id, tenant, email, name, isSuper, Tenancy.UserStatus.ACTIVE, null, Instant.now()),
            passwords.hash("a-password-123"),
            null,
            null));
    return id;
  }

  private UUID grant(UUID tenant, UUID userId, UUID project, String roleKey) {
    UUID id = UUID.randomUUID();
    access.insertMembership(
        new Tenancy.Membership(id, tenant, userId, project, roles.get(roleKey), Instant.now()));
    return id;
  }

  private Actor as(UUID userId, UUID project) {
    return actors.build(userId, acme, project);
  }

  private UUID membershipOf(UUID userId, UUID project) {
    return access.memberships(acme).stream()
        .filter(m -> m.userId().equals(userId) && project.equals(m.projectId()))
        .findFirst()
        .orElseThrow()
        .id();
  }

  @Nested
  @DisplayName("the Org admin")
  class OrgAdmin {

    @Test
    @DisplayName("sees every project and changes no work")
    void seesAndChangesNothing() {
      for (UUID project : new UUID[] {alpha, beta}) {
        Actor olgaThere = as(olga, project);
        assertEquals(project, olgaThere.projectId());
        assertTrue(olgaThere.can(PermissionKey.PROJECT_VIEW));
        assertTrue(olgaThere.can(PermissionKey.ORG_MONITOR));
        assertFalse(olgaThere.can(PermissionKey.MODULE_EDIT));
        assertFalse(olgaThere.can(PermissionKey.DELIVERABLE_UPDATE));
        assertFalse(olgaThere.can(PermissionKey.PROJECT_CONFIG));
      }
    }

    @Test
    @DisplayName("gives somebody else a role she does not hold herself, on a project")
    void staffsProjects() {
      accessUseCases.addMember(as(olga, beta), sam, roles.get("release"));
      assertTrue(as(sam, beta).can(PermissionKey.FNI_SIGNOFF));
    }

    @Test
    @DisplayName("changes and removes a project role that holds more than she does")
    void movesPeople() {
      UUID membership = membershipOf(dev, alpha);
      accessUseCases.changeMemberRole(as(olga, alpha), membership, roles.get("qa"));
      assertTrue(as(dev, alpha).can(PermissionKey.TICKET_MANAGE));
      accessUseCases.removeMember(as(olga, alpha), membership);
      assertTrue(access.membershipsOf(dev).isEmpty());
    }

    @Test
    @DisplayName("cannot give herself a role")
    void notHerself() {
      ServiceException refused =
          assertThrows(
              ServiceException.class,
              () -> accessUseCases.addMember(as(olga, alpha), olga, roles.get("admin")));
      assertEquals(ServiceException.Code.FORBIDDEN, refused.code());
      assertFalse(as(olga, alpha).can(PermissionKey.MODULE_EDIT));
    }

    @Test
    @DisplayName("invites somebody new straight onto a project with a working role")
    void invites() {
      accessUseCases.invite(
          as(olga, alpha), "new@acme.io", "New Person", roles.get("dev"), false, beta);
      assertTrue(
          access.memberships(acme).stream()
              .anyMatch(m -> beta.equals(m.projectId()) && m.roleId().equals(roles.get("dev"))));
    }

    @Test
    @DisplayName("cannot make another Org admin, or hand out a working role organisation-wide")
    void cannotAppoint() {
      assertThrows(
          ServiceException.class,
          () -> accessUseCases.grantOrganisationWide(as(olga, alpha), sam, roles.get("orgadmin")));
      assertThrows(
          ServiceException.class,
          () -> accessUseCases.grantOrganisationWide(as(olga, alpha), sam, roles.get("dev")));
    }

    @Test
    @DisplayName("an Admin can make an Org admin")
    void adminAppoints() {
      accessUseCases.grantOrganisationWide(as(anand, alpha), sam, roles.get("orgadmin"));
      assertTrue(as(sam, beta).can(PermissionKey.ORG_MONITOR));
    }

    @Test
    @DisplayName("somebody holding the same keys without oversight is still refused")
    void othersStillBound() {
      UUID manager = UUID.randomUUID();
      access.insertRole(
          new Tenancy.Role(
              manager, acme, "people", "People", "", "", false,
              java.util.EnumSet.of(
                  PermissionKey.PROJECT_VIEW, PermissionKey.PROJECT_MEMBERS_MANAGE,
                  PermissionKey.ADMIN_USERS_MANAGE)));
      access.insertMembership(
          new Tenancy.Membership(UUID.randomUUID(), acme, sam, null, manager, Instant.now()));
      assertThrows(
          ServiceException.class,
          () -> accessUseCases.changeMemberRole(as(sam, alpha), membershipOf(dev, alpha), roles.get("viewer")));
      UUID newcomer = seat(acme, "x@acme.io", "Xavier", false);
      assertThrows(
          ServiceException.class,
          () -> accessUseCases.addMember(as(sam, beta), newcomer, roles.get("release")));
    }
  }

  @Nested
  @DisplayName("the super admin")
  class SuperAdmin {

    private Actor root() {
      return actors.build(superAdmin, other, otherProject);
    }

    @Test
    @DisplayName("opening an organisation seats them there with no role, and logs it")
    void opens() {
      platform.openOrganisation(root(), acme);
      platform.openOrganisation(root(), acme);

      java.util.List<Tenancy.User> seats =
          access.findUsers(acme).stream().filter(u -> u.email().equals("root@platform.io")).toList();
      assertEquals(1, seats.size());
      UUID seatId = seats.get(0).id();
      assertTrue(access.membershipsOf(seatId).isEmpty());

      Actor inside = actors.build(seatId, acme, beta);
      assertTrue(inside.can(PermissionKey.PROJECT_VIEW));
      assertTrue(inside.can(PermissionKey.ORG_MONITOR));
      assertFalse(inside.can(PermissionKey.MODULE_EDIT));

      PlatformView view = platform.view(root());
      assertEquals(
          2,
          view.audit().stream().filter(entry -> entry.action().equals("organisation.opened")).count());
    }

    @Test
    @DisplayName("Org admins are listed apart from administrators, and can be added and removed")
    void listsOrgAdmins() {
      PlatformView.Organisation acmeView =
          platform.view(root()).organisations().stream()
              .filter(o -> o.id().equals(acme))
              .findFirst()
              .orElseThrow();
      assertEquals(
          java.util.List.of("olga@acme.io"),
          acmeView.orgAdmins().stream().map(PlatformView.ProjectAdministrator::email).toList());
      assertTrue(acmeView.orgWideAdmins().stream().noneMatch(a -> a.email().equals("olga@acme.io")));

      platform.assignOrgAdmin(root(), acme, "sam@acme.io", null);
      assertTrue(as(sam, alpha).can(PermissionKey.ORG_MONITOR));

      ServiceException twice =
          assertThrows(
              ServiceException.class, () -> platform.assignOrgAdmin(root(), acme, "anand@acme.io", null));
      assertEquals(ServiceException.Code.CONFLICT, twice.code());

      UUID samRow =
          access.memberships(acme).stream()
              .filter(m -> m.userId().equals(sam) && m.projectId() == null)
              .findFirst()
              .orElseThrow()
              .id();
      platform.removeOrgAdmin(root(), acme, samRow);
      assertTrue(access.membershipsOf(sam).isEmpty());
    }

    @Test
    @DisplayName("nobody else may open an organisation")
    void onlySuperAdmin() {
      assertThrows(ServiceException.class, () -> platform.openOrganisation(as(olga, alpha), other));
    }
  }
}
