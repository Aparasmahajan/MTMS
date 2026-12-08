package io.mtms.application.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.application.Actor;
import io.mtms.application.ActorFactory;
import io.mtms.application.ServiceException;
import io.mtms.domain.Permissions;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Requests;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.view.AllocationsView;
import io.mtms.domain.view.RequestView;
import io.mtms.infrastructure.notify.LoggingNotifier;
import io.mtms.infrastructure.persistence.memory.InMemoryAccessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryAllocationRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryDatabase;
import io.mtms.infrastructure.persistence.memory.InMemoryDiscussionRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryNotificationRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryOwnerRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProjectRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryRequestRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryStepRepository;
import io.mtms.infrastructure.persistence.memory.InMemorySupportRepositories;
import io.mtms.infrastructure.persistence.memory.InMemoryWorkRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Allocation (Phase 6f): who sees it, who sets it, the 100% rule, and moving a share between
 * projects by request.
 */
@DisplayName("allocation")
class AllocationsTest {

  private static final LocalDate TODAY = LocalDate.now();

  private InMemoryDatabase db;
  private InMemoryAccessRepository access;
  private ActorFactory actors;
  private AllocationUseCases allocations;
  private RequestUseCases requests;

  private final UUID acme = UUID.randomUUID();
  private final UUID alpha = UUID.randomUUID();
  private final UUID beta = UUID.randomUUID();
  private final Map<String, UUID> roles = new HashMap<>();
  private UUID olga;
  private UUID pam;
  private UUID bob;
  private UUID dev;

  @BeforeEach
  void setUp() {
    db = new InMemoryDatabase();
    access = new InMemoryAccessRepository(db);
    InMemoryProjectRepository projects =
        new InMemoryProjectRepository(
            db,
            new InMemoryStepRepository(db),
            new InMemoryOwnerRepository(db),
            new InMemoryDiscussionRepository(db),
            new InMemoryWorkRepository(db));
    actors = new ActorFactory(access, projects);
    allocations =
        new AllocationUseCases(
            new InMemoryAllocationRepository(db),
            access,
            projects,
            new MutationSupport(
                new InMemorySupportRepositories.AuditEntries(db),
                new InMemorySupportRepositories.Outbox(db),
                projects));
    requests =
        new RequestUseCases(
            new InMemoryRequestRepository(db),
            access,
            projects,
            new NotificationUseCases(
                new InMemoryNotificationRepository(db), access, new LoggingNotifier()),
            allocations);

    access.insertTenant(
        new Tenancy.Tenant(acme, "Acme", "acme", Tenancy.TenantStatus.ACTIVE, Instant.now()));
    projects.insert(new Projects.Project(alpha, acme, "ALPHA", "Alpha", "", true, false, Instant.now()));
    projects.insert(new Projects.Project(beta, acme, "BETA", "Beta", "", true, false, Instant.now()));
    for (Permissions.SeededRole seeded : Permissions.SEEDED_ROLES) {
      UUID id = UUID.randomUUID();
      roles.put(seeded.key(), id);
      access.insertRole(
          new Tenancy.Role(id, acme, seeded.key(), seeded.name(), "", "", true, seeded.permissions()));
    }
    olga = seat("olga@acme.io", "Olga");
    pam = seat("pam@acme.io", "Pam");
    bob = seat("bob@acme.io", "Bob");
    dev = seat("dev@acme.io", "Dev");
    grant(olga, null, "orgadmin");
    grant(pam, alpha, "subadmin");
    grant(bob, beta, "admin");
    grant(dev, alpha, "dev");
    grant(dev, beta, "dev");
  }

  private UUID seat(String email, String name) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(id, acme, email, name, false, Tenancy.UserStatus.ACTIVE, null, Instant.now()),
            "", null, null));
    return id;
  }

  private void grant(UUID userId, UUID project, String role) {
    access.insertMembership(
        new Tenancy.Membership(UUID.randomUUID(), acme, userId, project, roles.get(role), Instant.now()));
  }

  private Actor as(UUID userId, UUID project) {
    return actors.build(userId, acme, project);
  }

  private void set(UUID who, UUID project, int percent, LocalDate from, LocalDate to) {
    allocations.set(as(who, project), dev, project, percent, from, to, "", false, TODAY);
  }

  private AllocationsView.PersonRow devRow(AllocationsView view) {
    return view.people().stream().filter(p -> p.email().equals("dev@acme.io")).findFirst().orElseThrow();
  }

  @Test
  @DisplayName("a project admin sets their share; everyone's view shows it, and what is free")
  void setAndSee() {
    set(pam, alpha, 20, TODAY, null);
    set(bob, beta, 30, TODAY, null);

    AllocationsView asPam = allocations.view(as(pam, alpha), TODAY);
    AllocationsView.PersonRow row = devRow(asPam);
    assertEquals(50, row.allocatedToday());
    assertEquals(50, row.freeToday());
    assertEquals(2, row.rows().size());
    assertEquals(List.of(alpha.toString()), asPam.manageable());
    // BETA's note is not Pam's to read; ALPHA's is.
    assertNull(row.rows().stream().filter(r -> r.projectKey().equals("BETA")).findFirst().orElseThrow().note());
    assertEquals("", row.rows().stream().filter(r -> r.projectKey().equals("ALPHA")).findFirst().orElseThrow().note());
    assertEquals(4, asPam.people().size());
  }

  @Test
  @DisplayName("a developer cannot see or set it; a project admin cannot set another project's")
  void whoMay() {
    assertThrows(ServiceException.class, () -> allocations.view(as(dev, alpha), TODAY));
    assertThrows(
        ServiceException.class,
        () -> allocations.set(as(dev, alpha), dev, alpha, 10, TODAY, null, "", false, TODAY));
    assertThrows(ServiceException.class, () -> set(pam, beta, 10, TODAY, null));
    // The Org admin sets any project's, and sees everybody with every note.
    set(olga, beta, 10, TODAY, null);
    assertEquals(10, devRow(allocations.view(as(olga, alpha), TODAY)).allocatedToday());
  }

  @Test
  @DisplayName("only free time can be taken: past 100% is refused, exactly 100% is not")
  void hundredPercent() {
    set(bob, beta, 70, TODAY, null);
    set(pam, alpha, 30, TODAY, null);
    ServiceException refused =
        assertThrows(ServiceException.class, () -> set(pam, alpha, 40, TODAY, null));
    assertTrue(refused.getMessage().contains("30% free"), refused.getMessage());
    assertTrue(refused.getMessage().contains("BETA"), refused.getMessage());
    // A change covers only its own days: "70% until day 9" leaves the open-ended share after it.
    set(bob, beta, 70, TODAY, TODAY.plusDays(9));
    assertThrows(ServiceException.class, () -> set(pam, alpha, 100, TODAY.plusDays(10), null));
    // Ending BETA's share from day 10 frees the time after it.
    set(bob, beta, 0, TODAY.plusDays(10), null);
    set(pam, alpha, 100, TODAY.plusDays(10), null);
    // Lowering is always allowed.
    set(pam, alpha, 10, TODAY, null);
  }

  @Test
  @DisplayName("an Org admin may over-allocate, but only by saying so")
  void overAllocate() {
    set(bob, beta, 80, TODAY, null);
    assertThrows(
        ServiceException.class,
        () -> allocations.set(as(olga, alpha), dev, alpha, 50, TODAY, null, "", false, TODAY));
    allocations.set(as(olga, alpha), dev, alpha, 50, TODAY, null, "crunch", true, TODAY);
    assertEquals(130, devRow(allocations.view(as(olga, alpha), TODAY)).allocatedToday());
    // A project admin cannot, even asking.
    assertThrows(
        ServiceException.class,
        () -> allocations.set(as(bob, beta), dev, beta, 90, TODAY, null, "", true, TODAY));
  }

  @Test
  @DisplayName("a share request: ALPHA asks BETA; accepting moves the time and closes it")
  void shareRequest() {
    set(bob, beta, 80, TODAY, null);
    set(pam, alpha, 20, TODAY, null);
    LocalDate from = TODAY.plusDays(7);
    LocalDate to = TODAY.plusDays(20);

    UUID id =
        requests.raise(
            as(pam, alpha), beta, "share", dev, "Need Dev for the January drop.", null,
            new Requests.Share(alpha, 30, from, to), TODAY);

    // Pam sees it on ALPHA's list as sent; Bob on BETA's, with Accept and Decline.
    RequestView onBeta = requests.forProject(as(bob, beta)).get(0);
    assertEquals(List.of("accepted", "declined"), onBeta.next());
    assertEquals("ALPHA", onBeta.shareProjectKey());
    assertEquals(30, onBeta.sharePercent());
    RequestView onAlpha = requests.forProject(as(pam, alpha)).get(0);
    assertTrue(onAlpha.next().isEmpty());
    assertTrue(onAlpha.canReply());
    // Pam cannot answer her own ask.
    assertThrows(ServiceException.class, () -> requests.move(as(pam, alpha), id, "accepted"));

    requests.move(as(bob, beta), id, "accepted");
    assertEquals("done", requests.forProject(as(bob, beta)).get(0).status());
    assertEquals(50, allocations.held(acme, dev, beta, from, to));
    assertEquals(50, allocations.held(acme, dev, alpha, from, to));
    assertEquals(80, allocations.held(acme, dev, beta, to.plusDays(1), null));
    assertEquals(20, allocations.held(acme, dev, alpha, to.plusDays(1), null));
  }

  @Test
  @DisplayName("a share cannot ask for more than the project holds, then or by the time it is accepted")
  void shareLimits() {
    set(bob, beta, 40, TODAY, null);
    assertThrows(
        ServiceException.class,
        () ->
            requests.raise(
                as(pam, alpha), beta, "share", dev, "All of it", null,
                new Requests.Share(alpha, 50, TODAY, null), TODAY));
    UUID id =
        requests.raise(
            as(pam, alpha), beta, "share", dev, "Some", null,
            new Requests.Share(alpha, 40, TODAY, null), TODAY);
    set(bob, beta, 10, TODAY, null);
    assertThrows(ServiceException.class, () -> requests.move(as(bob, beta), id, "accepted"));
    // A developer cannot ask.
    assertThrows(
        ServiceException.class,
        () ->
            requests.raise(
                as(dev, alpha), beta, "share", dev, "Me", null,
                new Requests.Share(alpha, 5, TODAY, null), TODAY));
  }
}
