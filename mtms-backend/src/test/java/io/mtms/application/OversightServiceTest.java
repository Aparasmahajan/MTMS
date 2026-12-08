package io.mtms.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.domain.Permissions;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Work;
import io.mtms.domain.view.OversightView;
import io.mtms.infrastructure.cache.InMemorySnapshotCache;
import io.mtms.infrastructure.persistence.memory.InMemoryAccessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryDatabase;
import io.mtms.infrastructure.persistence.memory.InMemoryDiscussionRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryNotificationRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryOwnerRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProjectRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryStepRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryWorkRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The Organisation screens' figures (Phase 5, step 3), counted on a Wednesday so "this
 * week", "overdue" and "on leave today" have one right answer.
 */
@DisplayName("the organisation at a glance")
class OversightServiceTest {

  /**
   * The latest Wednesday. Relative rather than fixed because work logs are loaded for the last
   * 120 days only: a fixed date would make this test fail by itself some months from now.
   */
  private static final LocalDate TODAY =
      LocalDate.now().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.WEDNESDAY));

  private InMemoryDatabase db;
  private InMemoryAccessRepository access;
  private ActorFactory actors;
  private OversightService oversight;

  private final UUID acme = UUID.randomUUID();
  private final UUID alpha = UUID.randomUUID();
  private final UUID beta = UUID.randomUUID();
  private final Map<String, UUID> roles = new HashMap<>();
  private UUID olga;
  private UUID dev;
  private UUID sam;
  private UUID viewer;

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
    SnapshotService snapshots =
        new SnapshotService(
            projects,
            access,
            new InMemoryNotificationRepository(db),
            new InMemorySnapshotCache(),
            "https://tms.example/browse");
    oversight = new OversightService(projects, access, actors, snapshots);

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
    dev = seat("dev@acme.io", "Dev");
    sam = seat("sam@acme.io", "Sam");
    viewer = seat("vic@acme.io", "Vic");
    grant(olga, null, "orgadmin");
    grant(dev, alpha, "dev");
    grant(sam, beta, "dev");
    grant(viewer, null, "viewer");

    UUID subModule = UUID.randomUUID();
    db.subModules.add(
        new Modules.SubModule(subModule, alpha, "CFX", "Feed", null, null, null, null, Instant.now()));
    owner(subModule, dev, TODAY.minusDays(5)); // overdue
    owner(subModule, dev, TODAY.plusDays(2)); // due this week, Friday

    log(dev, TODAY.minusDays(1), "3", subModule);
    log(dev, TODAY.minusDays(7), "2", subModule);
    db.leave.add(
        new Work.Leave(
            UUID.randomUUID(), beta, sam, TODAY.minusDays(1), TODAY.plusDays(1), "Vacation", false,
            "", "Sam", Instant.now()));
  }

  private UUID seat(String email, String name) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(
                id, acme, email, name, false, Tenancy.UserStatus.ACTIVE, null, Instant.now()),
            "",
            null,
            null));
    return id;
  }

  private void grant(UUID userId, UUID project, String role) {
    access.insertMembership(
        new Tenancy.Membership(UUID.randomUUID(), acme, userId, project, roles.get(role), Instant.now()));
  }

  private void owner(UUID subModule, UUID userId, LocalDate due) {
    db.owners.add(
        new Owners.Owner(
            UUID.randomUUID(), alpha, Scope.SUB_MODULE, subModule, null, userId, Instant.now(),
            null, due, Owners.Status.NOT_STARTED, null, null, false));
  }

  private void log(UUID userId, LocalDate date, String hours, UUID subModule) {
    db.workLogs.add(
        new Work.Log(
            UUID.randomUUID(), alpha, userId, subModule, null, null, date, new BigDecimal(hours),
            "worked", null, Instant.now(), Instant.now()));
  }

  private OversightView asOlga() {
    return oversight.of(actors.build(olga, acme, alpha), TODAY);
  }

  private OversightView.PersonRow person(OversightView view, UUID userId) {
    return view.people().stream()
        .filter(row -> row.userId().equals(userId.toString()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  @DisplayName("every project, with its overdue work and the people who can open it")
  void projects() {
    OversightView view = asOlga();
    assertEquals(2, view.projects().size());
    OversightView.ProjectRow alphaRow =
        view.projects().stream().filter(row -> row.key().equals("ALPHA")).findFirst().orElseThrow();
    assertEquals(1, alphaRow.subModules());
    assertEquals(1, alphaRow.overdueAssignments());
    // Dev on the project, plus Olga and Vic, whose roles cover every project.
    assertEquals(3, alphaRow.people());
    assertEquals(TODAY.minusDays(2).toString(), view.weekStart());
  }

  @Test
  @DisplayName("a person's open work, this week, overdue and hours, across projects")
  void people() {
    OversightView.PersonRow devRow = person(asOlga(), dev);
    assertEquals(2, devRow.active());
    assertEquals(1, devRow.dueThisWeek());
    assertEquals(1, devRow.overdue());
    assertEquals(0, new BigDecimal("3").compareTo(devRow.hoursThisWeek()));
    assertEquals(0, new BigDecimal("2").compareTo(devRow.hoursLastWeek()));
    assertEquals(2, devRow.assignments().size());
    assertEquals(TODAY.minusDays(1).toString(), devRow.recentLogs().get(0).workDate());
    assertEquals("ALPHA", devRow.projects().get(0).projectKey());
    assertFalse(devRow.onLeaveToday());
  }

  @Test
  @DisplayName("somebody on nothing, on leave today")
  void freeAndOnLeave() {
    OversightView.PersonRow samRow = person(asOlga(), sam);
    assertEquals(0, samRow.active());
    assertTrue(samRow.onLeaveToday());
    assertEquals(1, samRow.leave().size());
  }

  @Test
  @DisplayName("leave up to twelve weeks ahead is sent, for the Workload tab; past leave is not")
  void leaveAhead() {
    db.leave.add(
        new Work.Leave(
            UUID.randomUUID(), alpha, dev, TODAY.plusDays(60), TODAY.plusDays(62), "Leave", false,
            "", "Dev", Instant.now()));
    db.leave.add(
        new Work.Leave(
            UUID.randomUUID(), alpha, dev, TODAY.plusDays(120), TODAY.plusDays(121), "Leave", false,
            "", "Dev", Instant.now()));
    db.leave.add(
        new Work.Leave(
            UUID.randomUUID(), alpha, dev, TODAY.minusDays(10), TODAY.minusDays(9), "Leave", false,
            "", "Dev", Instant.now()));
    OversightView.PersonRow devRow = person(asOlga(), dev);
    assertEquals(1, devRow.leave().size());
    assertEquals(TODAY.plusDays(60).toString(), devRow.leave().get(0).startDate());
    assertFalse(devRow.onLeaveToday());
  }

  @Test
  @DisplayName("refused without org.monitor across the organisation")
  void refused() {
    assertThrows(
        ServiceException.class, () -> oversight.of(actors.build(viewer, acme, alpha), TODAY));
    assertThrows(ServiceException.class, () -> oversight.of(actors.build(dev, acme, alpha), TODAY));
  }
}
