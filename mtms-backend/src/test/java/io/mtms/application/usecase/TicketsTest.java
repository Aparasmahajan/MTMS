package io.mtms.application.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.SnapshotService;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Tickets;
import io.mtms.domain.view.Snapshot;
import io.mtms.domain.view.Views;
import io.mtms.infrastructure.cache.InMemorySnapshotCache;
import io.mtms.infrastructure.notify.LoggingNotifier;
import io.mtms.infrastructure.persistence.memory.InMemoryAccessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryDatabase;
import io.mtms.infrastructure.persistence.memory.InMemoryDiscussionRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryNotificationRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryOwnerRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProcessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProjectRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryStepRepository;
import io.mtms.infrastructure.persistence.memory.InMemorySubModuleRepository;
import io.mtms.infrastructure.persistence.memory.InMemorySupportRepositories;
import io.mtms.infrastructure.persistence.memory.InMemoryTicketRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryWorkRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Tickets: opening, moving, assigning, editing, stages, delay causes, and the board. */
@DisplayName("tickets")
class TicketsTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final Instant START = LocalDate.of(2027, 1, 13).atTime(10, 0).toInstant(ZoneOffset.UTC);

  /** A clock the test can move forward, for time in stage. */
  private static final class MovableClock extends Clock {
    Instant now = START;

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private InMemoryDatabase db;
  private InMemoryAccessRepository access;
  private InMemoryTicketRepository ticketRows;
  private InMemoryNotificationRepository inbox;
  private DiscussionUseCases discussions;
  private TicketUseCases tickets;
  private SnapshotService snapshots;
  private MovableClock clock;

  private UUID projectId;
  private UUID moduleId;
  private UUID subModuleId;
  private UUID adminId;
  private UUID qaId;
  private UUID devId;
  private UUID viewerId;

  @BeforeEach
  void setUp() {
    db = new InMemoryDatabase();
    access = new InMemoryAccessRepository(db);
    InMemoryOwnerRepository ownerRows = new InMemoryOwnerRepository(db);
    InMemorySubModuleRepository subModules = new InMemorySubModuleRepository(db);
    InMemoryDiscussionRepository discussionRows = new InMemoryDiscussionRepository(db);
    ticketRows = new InMemoryTicketRepository(db);
    InMemoryStepRepository steps = new InMemoryStepRepository(db);
    InMemoryProjectRepository projects =
        new InMemoryProjectRepository(
            db, steps, ownerRows, discussionRows, new InMemoryWorkRepository(db),
            new InMemoryProcessRepository(db), ticketRows);
    MutationSupport support =
        new MutationSupport(
            new InMemorySupportRepositories.AuditEntries(db),
            new InMemorySupportRepositories.Outbox(db),
            projects);
    inbox = new InMemoryNotificationRepository(db);
    NotificationUseCases notifications =
        new NotificationUseCases(inbox, access, new LoggingNotifier());
    OwnerUseCases owners = new OwnerUseCases(ownerRows, subModules, projects, access, notifications, support);
    discussions = new DiscussionUseCases(discussionRows, subModules, access, notifications, support);
    clock = new MovableClock();
    tickets =
        new TicketUseCases(
            ticketRows, discussionRows, discussions, subModules, projects, ownerRows, access,
            notifications, support, clock);
    snapshots =
        new SnapshotService(projects, access, inbox, new InMemorySnapshotCache(), "https://tms.example/browse");

    access.insertTenant(
        new Tenancy.Tenant(TENANT, "Azalio", "azalio", Tenancy.TenantStatus.ACTIVE, Instant.now()));
    projectId = UUID.randomUUID();
    projects.insert(
        new Projects.Project(projectId, TENANT, "CR_AUTOMATION", "CR", "", true, false, Instant.now()));
    projects.addConfigValue(projectId, Projects.ConfigList.MODULES, "SBC", 0);
    moduleId = projects.config(projectId).moduleNamed("SBC").map(Modules.Module::id).orElseThrow();
    subModuleId = UUID.randomUUID();
    subModules.insert(
        new Modules.SubModule(
            subModuleId, projectId, "SBC", "5_SIP_FILTER", null, null, null, null, null, Instant.now()));
    Tickets.defaultStages(projectId, START).forEach(ticketRows::insertStage);

    adminId = user("Paras");
    qaId = user("Asha");
    devId = user("Dhruv");
    viewerId = user("Kiran");
    owners.assign(admin(), Scope.SUB_MODULE, subModuleId, null, devId);
  }

  // --- people ------------------------------------------------------------------

  private UUID user(String name) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(id, TENANT, name.toLowerCase() + "@example.test", name, false,
                Tenancy.UserStatus.ACTIVE, null, Instant.now()),
            "hash", null, null));
    return id;
  }

  private Actor actor(UUID id, String name, Set<PermissionKey> permissions) {
    return new Actor(id, TENANT, name, name.toLowerCase() + "@example.test", false, projectId,
        permissions, Set.of());
  }

  private Actor admin() {
    return actor(adminId, "Paras",
        Set.of(PermissionKey.PROJECT_VIEW, PermissionKey.PROJECT_CONFIG,
            PermissionKey.ASSIGNMENT_MANAGE, PermissionKey.TICKET_MANAGE));
  }

  private Actor qa() {
    return actor(qaId, "Asha", Set.of(PermissionKey.PROJECT_VIEW, PermissionKey.TICKET_MANAGE));
  }

  private Actor dev() {
    return actor(devId, "Dhruv", Set.of(PermissionKey.PROJECT_VIEW, PermissionKey.DELIVERABLE_UPDATE));
  }

  private Actor viewer() {
    return actor(viewerId, "Kiran", Set.of(PermissionKey.PROJECT_VIEW));
  }

  // --- helpers -----------------------------------------------------------------

  private TicketUseCases.OpenRequest question(String topic) {
    return request("question", topic, null, null, null, null, null);
  }

  private TicketUseCases.OpenRequest request(
      String type, String topic, String severity, Integer delayDays, String cause, String phase,
      UUID assigneeId) {
    return new TicketUseCases.OpenRequest(
        Scope.SUB_MODULE, subModuleId, type, topic, "details", severity, null, delayDays, cause,
        null, null, phase, assigneeId);
  }

  private Tickets.Ticket ticket(UUID threadId) {
    return ticketRows.find(projectId, threadId).orElseThrow();
  }

  private Tickets.Stage stage(String label) {
    return ticketRows.stages(projectId).stream()
        .filter(stage -> stage.label().equals(label))
        .findFirst()
        .orElseThrow();
  }

  private List<Notifications.Notification> inboxOf(UUID userId) {
    return inbox.inbox(TENANT, userId, 50);
  }

  private static ServiceException.Code code(Runnable action) {
    return assertThrows(ServiceException.class, action::run).code();
  }

  private TicketUseCases.Details details(String topic, String severity, boolean severityPresent) {
    return new TicketUseCases.Details(
        topic, null, severity, severityPresent, null, false, null, false, null, false, null, false,
        null, false, null, false);
  }

  private TicketUseCases.Details due(LocalDate date) {
    return new TicketUseCases.Details(
        null, null, null, false, date, true, null, false, null, false, null, false, null, false,
        null, false);
  }

  // --- tests -------------------------------------------------------------------

  @Nested
  @DisplayName("opening")
  class Opening {

    @Test
    @DisplayName("anybody who can see the project opens one; it starts in the first open stage, numbered")
    void viewerOpens() {
      UUID first = tickets.open(viewer(), question("Which CIQ template?"));
      UUID second = tickets.open(dev(), question("Is staging up?"));

      assertEquals(1, ticket(first).number());
      assertEquals(2, ticket(second).number());
      assertEquals(stage("Open").id(), ticket(first).stageId());
      assertEquals(Tickets.Type.QUESTION, ticket(first).type());
      assertEquals(
          Tickets.EventKind.CREATED,
          ticketRows.load(projectId).eventsOf(first).get(0).kind());
    }

    @Test
    @DisplayName("assigning or setting a due date while opening needs ticket.manage")
    void assignNeedsManage() {
      assertEquals(
          ServiceException.Code.FORBIDDEN,
          code(() -> tickets.open(viewer(), request("issue", "x", null, null, null, null, devId))));
      assertEquals(
          ServiceException.Code.FORBIDDEN,
          code(
              () ->
                  tickets.open(
                      viewer(),
                      new TicketUseCases.OpenRequest(
                          Scope.SUB_MODULE, subModuleId, "issue", "x", "", null,
                          LocalDate.of(2027, 2, 1), null, null, null, null, null, null))));

      UUID id = tickets.open(qa(), request("issue", "Broken YAML", null, null, null, null, devId));
      assertEquals(devId, ticket(id).assigneeId());
      assertTrue(inboxOf(devId).stream().anyMatch(n -> n.title().contains("assigned you #1")));
    }

    @Test
    @DisplayName("a delay needs days and one of the project's causes, and tells the people on the work")
    void delay() {
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.open(viewer(), request("delay", "Late", null, null, "Dependency", null, null))));
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.open(viewer(), request("delay", "Late", null, 3, "Weather", null, null))));

      UUID id = tickets.open(viewer(), request("delay", "Waiting on vendor", null, 3, "Dependency", null, null));

      assertEquals(3, ticket(id).delayDays());
      assertEquals("Dependency", ticket(id).cause());
      List<Notifications.Notification> devInbox =
          inboxOf(devId).stream().filter(n -> n.kind() == Notifications.Kind.TICKET).toList();
      assertEquals(1, devInbox.size());
      assertEquals(Notifications.Kind.TICKET, devInbox.get(0).kind());
      assertEquals("/tickets?ticket=" + id, devInbox.get(0).link());
      assertTrue(inboxOf(viewerId).isEmpty(), "the person raising it is not told about their own ticket");
    }

    @Test
    @DisplayName("a defect needs a severity and a phase, and CHILD_REQ_ID is a number")
    void defect() {
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.open(viewer(), request("defect", "Crash", null, null, null, "Staging test", null))));
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.open(viewer(), request("defect", "Crash", "High", null, null, null, null))));
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(
              () ->
                  tickets.open(
                      viewer(),
                      new TicketUseCases.OpenRequest(
                          Scope.SUB_MODULE, subModuleId, "defect", "Crash", "", "High", null, null,
                          null, "TMS-1", "abc", "Staging test", null))));

      UUID id =
          tickets.open(
              viewer(),
              new TicketUseCases.OpenRequest(
                  Scope.SUB_MODULE, subModuleId, "defect", "Crash", "", "high", null, null, null,
                  "TMS-1", "123", "Staging test", null));
      assertEquals("High", ticket(id).severity());
      assertEquals("TMS-1", ticket(id).ticketKey());
      assertEquals("123", ticket(id).childReqId());
    }

    @Test
    @DisplayName("an unknown type is refused")
    void unknownType() {
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.open(viewer(), request("bug", "x", null, null, null, null, null))));
    }
  }

  @Nested
  @DisplayName("moving and assigning")
  class Moving {

    @Test
    @DisplayName("only the assignee or somebody who manages tickets moves one")
    void whoMoves() {
      UUID id = tickets.open(viewer(), question("Which template?"));
      UUID inProgress = stage("In progress").id();

      assertEquals(ServiceException.Code.FORBIDDEN, code(() -> tickets.move(dev(), id, inProgress)));
      assertEquals(ServiceException.Code.FORBIDDEN, code(() -> tickets.move(viewer(), id, inProgress)));

      tickets.assign(qa(), id, devId);
      tickets.move(dev(), id, inProgress);
      assertEquals(inProgress, ticket(id).stageId());

      tickets.move(qa(), id, stage("Open").id());
      assertEquals(stage("Open").id(), ticket(id).stageId());
    }

    @Test
    @DisplayName("a closed stage stamps resolved; moving out again clears it")
    void resolved() {
      UUID id = tickets.open(viewer(), question("Which template?"));
      tickets.move(qa(), id, stage("Resolved").id());
      assertEquals(START, ticket(id).resolvedAt());

      clock.now = START.plus(Duration.ofDays(1));
      tickets.move(qa(), id, stage("Won't fix").id());
      assertEquals(START, ticket(id).resolvedAt(), "closed to closed keeps the first resolution");

      tickets.move(qa(), id, stage("In progress").id());
      assertNull(ticket(id).resolvedAt());
    }

    @Test
    @DisplayName("a move tells the assignee and whoever opened it, not the mover")
    void moveNotifies() {
      UUID id = tickets.open(viewer(), question("Which template?"));
      tickets.assign(qa(), id, devId);
      int before = inboxOf(viewerId).size();

      tickets.move(dev(), id, stage("In progress").id());

      assertEquals(before + 1, inboxOf(viewerId).size());
      assertTrue(inboxOf(viewerId).get(0).title().contains("In progress"));
      assertFalse(inboxOf(devId).stream().anyMatch(n -> n.title().contains("moved")));
    }

    @Test
    @DisplayName("an archived stage cannot be moved into")
    void archivedStage() {
      UUID id = tickets.open(viewer(), question("x"));
      UUID wontFix = stage("Won't fix").id();
      tickets.updateStage(admin(), wontFix, null, null, true);
      assertEquals(ServiceException.Code.CONFLICT, code(() -> tickets.move(qa(), id, wontFix)));
    }

    @Test
    @DisplayName("assigning needs ticket.manage")
    void assignNeedsManage() {
      UUID id = tickets.open(viewer(), question("x"));
      assertEquals(ServiceException.Code.FORBIDDEN, code(() -> tickets.assign(dev(), id, devId)));
      tickets.assign(qa(), id, devId);
      tickets.assign(qa(), id, null);
      assertNull(ticket(id).assigneeId());
      assertEquals(
          List.of(Tickets.EventKind.CREATED, Tickets.EventKind.ASSIGN, Tickets.EventKind.ASSIGN),
          ticketRows.load(projectId).eventsOf(id).stream().map(Tickets.Event::kind).toList());
    }

    @Test
    @DisplayName("a topic raised before tickets is numbered and staged the first time it is touched")
    void legacyThread() {
      UUID threadId = discussions.openThread(viewer(), Scope.SUB_MODULE, subModuleId, "Old topic", "hi");
      assertEquals(0, ticket(threadId).number());

      tickets.move(qa(), threadId, stage("In progress").id());

      assertEquals(1, ticket(threadId).number());
      assertEquals(stage("In progress").id(), ticket(threadId).stageId());
    }
  }

  @Nested
  @DisplayName("editing")
  class Editing {

    @Test
    @DisplayName("whoever opened it, or a ticket manager, edits the details; nobody else")
    void whoEdits() {
      UUID id = tickets.open(viewer(), question("Typo"));
      assertEquals(
          ServiceException.Code.FORBIDDEN,
          code(() -> tickets.edit(dev(), id, details("Mine now", null, false))));

      tickets.edit(viewer(), id, details("Fixed title", "Low", true));
      assertEquals("Fixed title", db.threads.stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow().topic());
      assertEquals("Low", ticket(id).severity());

      tickets.edit(qa(), id, details(null, null, true));
      assertNull(ticket(id).severity());
    }

    @Test
    @DisplayName("a due date is set only by a ticket manager")
    void dueDate() {
      UUID id = tickets.open(viewer(), question("x"));
      assertEquals(
          ServiceException.Code.FORBIDDEN,
          code(() -> tickets.edit(viewer(), id, due(LocalDate.of(2027, 1, 20)))));
      tickets.edit(qa(), id, due(LocalDate.of(2027, 1, 20)));
      assertEquals(LocalDate.of(2027, 1, 20), ticket(id).dueDate());
      assertTrue(ticket(id).isOverdue(Tickets.Category.OPEN, LocalDate.of(2027, 1, 21)));
      assertFalse(ticket(id).isOverdue(Tickets.Category.CLOSED, LocalDate.of(2027, 1, 21)));
    }
  }

  @Nested
  @DisplayName("stages and delay causes")
  class Configuring {

    @Test
    @DisplayName("only project.config changes stages")
    void needsConfig() {
      assertEquals(ServiceException.Code.FORBIDDEN, code(() -> tickets.addStage(qa(), "Blocked", "active")));
      UUID id = tickets.addStage(admin(), "Blocked", "active");
      assertEquals("Blocked", ticketRows.findStage(projectId, id).orElseThrow().label());
      assertEquals(4, ticketRows.findStage(projectId, id).orElseThrow().orderIndex());
    }

    @Test
    @DisplayName("labels are unique and the last open stage cannot go")
    void rules() {
      assertEquals(ServiceException.Code.CONFLICT, codeOrConflict(() -> tickets.addStage(admin(), "open", "open")));
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.updateStage(admin(), stage("Open").id(), null, null, true)));
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.updateStage(admin(), stage("Open").id(), null, "active", null)));

      tickets.addStage(admin(), "Triage", "open");
      tickets.updateStage(admin(), stage("Open").id(), "Raised", null, true);
      assertTrue(stage("Raised").isArchived());
      UUID id = tickets.open(viewer(), question("x"));
      assertEquals(stage("Triage").id(), ticket(id).stageId());
    }

    @Test
    @DisplayName("reordering takes every active stage once")
    void reorder() {
      List<UUID> ids = ticketRows.stages(projectId).stream().map(Tickets.Stage::id).toList();
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.reorderStages(admin(), ids.subList(0, 2))));
      tickets.reorderStages(admin(), List.of(ids.get(3), ids.get(2), ids.get(1), ids.get(0)));
      assertEquals(0, ticketRows.findStage(projectId, ids.get(3)).orElseThrow().orderIndex());
      assertEquals(3, ticketRows.findStage(projectId, ids.get(0)).orElseThrow().orderIndex());
    }

    @Test
    @DisplayName("delay causes are the admin's list, and a delay must use one of them")
    void delayCauses() {
      assertEquals(
          ServiceException.Code.FORBIDDEN,
          code(() -> tickets.updateDelayCauses(qa(), List.of("Weather"))));
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.updateDelayCauses(admin(), List.of(" ", ""))));

      tickets.updateDelayCauses(admin(), List.of("Weather", " Weather ", "Vendor"));
      assertEquals(List.of("Weather", "Vendor"), ticketRows.settings(projectId).delayCauses());

      tickets.open(viewer(), request("delay", "Storm", null, 1, "Weather", null, null));
      assertEquals(
          ServiceException.Code.VALIDATION_FAILED,
          code(() -> tickets.open(viewer(), request("delay", "Late", null, 1, "Dependency", null, null))));
    }

    private ServiceException.Code codeOrConflict(Runnable action) {
      ServiceException.Code code = code(action);
      return code == ServiceException.Code.VALIDATION_FAILED ? ServiceException.Code.CONFLICT : code;
    }
  }

  @Nested
  @DisplayName("the board")
  class Board {

    @Test
    @DisplayName("every live ticket is on the snapshot, with its stage, scope and what the reader may do")
    void snapshot() {
      UUID onModule =
          tickets.open(
              viewer(),
              new TicketUseCases.OpenRequest(
                  Scope.MODULE, moduleId, "redesign", "Split SBC", "", null, null, null, null, null,
                  null, null, null));
      UUID onSubModule = tickets.open(viewer(), request("issue", "Broken YAML", null, null, null, null, null));
      tickets.assign(qa(), onSubModule, devId);

      Snapshot asDev = snapshots.of(dev());
      assertEquals(2, asDev.tickets().size());
      Views.ThreadView issue =
          asDev.tickets().stream().filter(t -> t.id().equals(onSubModule.toString())).findFirst().orElseThrow();
      assertEquals("issue", issue.type());
      assertEquals("Open", issue.stageLabel());
      assertEquals("open", issue.stageCategory());
      assertEquals("Dhruv", issue.assigneeName());
      assertEquals("SBC", issue.moduleName());
      assertEquals(subModuleId.toString(), issue.subModuleId());
      assertTrue(issue.canMove(), "the assignee moves their own ticket");
      assertFalse(issue.canAssign());
      assertFalse(issue.canEdit());

      Views.ThreadView redesign =
          asDev.tickets().stream().filter(t -> t.id().equals(onModule.toString())).findFirst().orElseThrow();
      assertFalse(redesign.canMove());
      assertNull(redesign.subModuleId());
      assertEquals("SBC", redesign.scopeLabel());

      Snapshot asViewer = snapshots.of(viewer());
      assertTrue(
          asViewer.tickets().stream().allMatch(t -> t.canEdit() && !t.canMove()),
          "the opener edits but does not move");

      // The same views hang off the sub-module and the module.
      Views.SubModuleView row =
          asDev.subModules().stream().filter(s -> s.id().equals(subModuleId.toString())).findFirst().orElseThrow();
      assertEquals(1, row.threads().size());
      assertEquals(1, row.threads().get(0).number() > 0 ? 1 : 0);
      assertEquals(
          1,
          asDev.config().modules().stream().filter(m -> m.name().equals("SBC")).findFirst().orElseThrow()
              .threads().size());

      assertEquals(4, asDev.config().ticketStages().size());
      assertEquals(2, asDev.config().ticketStages().get(0).tickets());
      assertEquals(Tickets.DEFAULT_DELAY_CAUSES, asDev.config().delayCauses());
    }

    @Test
    @DisplayName("time in each stage is measured from the stage history, finished stays only")
    void timing() {
      UUID a = tickets.open(viewer(), question("a"));
      UUID b = tickets.open(viewer(), question("b"));
      clock.now = START.plus(Duration.ofDays(2));
      tickets.move(qa(), a, stage("In progress").id());
      clock.now = START.plus(Duration.ofDays(4));
      tickets.move(qa(), b, stage("In progress").id());
      clock.now = START.plus(Duration.ofDays(5));
      tickets.move(qa(), a, stage("Resolved").id());

      Snapshot snapshot = snapshots.of(qa());
      Views.TicketTimingView open =
          snapshot.ticketTiming().stream().filter(t -> t.label().equals("Open")).findFirst().orElseThrow();
      assertEquals(3.0, open.medianDays());
      assertEquals(2, open.measured());
      assertEquals(0, open.current());

      Views.TicketTimingView working =
          snapshot.ticketTiming().stream().filter(t -> t.label().equals("In progress")).findFirst().orElseThrow();
      assertEquals(3.0, working.medianDays());
      assertEquals(1, working.measured());
      assertEquals(1, working.current());

      Views.ThreadView resolved =
          snapshot.tickets().stream().filter(t -> t.id().equals(a.toString())).findFirst().orElseThrow();
      assertNotNull(resolved.resolvedAt());
      assertEquals(START.plus(Duration.ofDays(5)).toString(), resolved.inStageSince());
      assertEquals(3, resolved.history().size());
    }

    @Test
    @DisplayName("an archived ticket leaves the board")
    void archived() {
      UUID id = tickets.open(viewer(), question("x"));
      discussions.archiveThread(viewer(), id);
      assertTrue(snapshots.of(viewer()).tickets().isEmpty());
    }
  }

  @Test
  @DisplayName("spells pair each stage entry with the next, and the median is the middle")
  void spells() {
    UUID thread = UUID.randomUUID();
    UUID open = UUID.randomUUID();
    UUID working = UUID.randomUUID();
    List<Tickets.Event> events =
        List.of(
            new Tickets.Event(UUID.randomUUID(), projectId, thread, Tickets.EventKind.CREATED, null, open, "", null, START),
            new Tickets.Event(UUID.randomUUID(), projectId, thread, Tickets.EventKind.ASSIGN, null, null, "", null, START.plusSeconds(60)),
            new Tickets.Event(UUID.randomUUID(), projectId, thread, Tickets.EventKind.STAGE, open, working, "", null, START.plus(Duration.ofDays(1))));
    List<Tickets.Spell> spells = Tickets.spells(events);
    assertEquals(2, spells.size());
    assertEquals(START.plus(Duration.ofDays(1)), Tickets.inStageSince(spells, thread));
    assertEquals(2.5, Tickets.median(List.of(1.0, 4.0, 2.0, 3.0)));
    assertNull(Tickets.median(List.of()));
  }
}
