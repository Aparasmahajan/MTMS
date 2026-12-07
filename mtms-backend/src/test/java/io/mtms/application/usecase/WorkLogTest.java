package io.mtms.application.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Work;
import io.mtms.infrastructure.notify.LoggingNotifier;
import io.mtms.infrastructure.persistence.memory.InMemoryAccessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryDatabase;
import io.mtms.infrastructure.persistence.memory.InMemoryDiscussionRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryNotificationRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryOwnerRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProjectRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryStepRepository;
import io.mtms.infrastructure.persistence.memory.InMemorySubModuleRepository;
import io.mtms.infrastructure.persistence.memory.InMemorySupportRepositories;
import io.mtms.infrastructure.persistence.memory.InMemoryWorkRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** The daily work log, leave, settings and due-date reminders. */
@DisplayName("work log and leave")
class WorkLogTest {

  private static final UUID TENANT = UUID.randomUUID();
  /** A Wednesday. */
  private static final LocalDate TODAY = LocalDate.of(2027, 1, 13);

  private InMemoryDatabase db;
  private InMemoryAccessRepository access;
  private InMemoryOwnerRepository ownerRows;
  private InMemorySubModuleRepository subModules;
  private InMemoryProjectRepository projects;
  private InMemoryWorkRepository workRows;
  private InMemoryNotificationRepository inbox;
  private OwnerUseCases owners;
  private WorkUseCases work;
  private ReminderUseCases reminders;

  private UUID projectId;
  private UUID subModuleId;
  private UUID otherSubModuleId;
  private UUID managerId;
  private UUID bhavnish;
  private UUID dhruv;

  @BeforeEach
  void setUp() {
    db = new InMemoryDatabase();
    access = new InMemoryAccessRepository(db);
    ownerRows = new InMemoryOwnerRepository(db);
    subModules = new InMemorySubModuleRepository(db);
    workRows = new InMemoryWorkRepository(db);
    InMemoryStepRepository steps = new InMemoryStepRepository(db);
    projects =
        new InMemoryProjectRepository(
            db, steps, ownerRows, new InMemoryDiscussionRepository(db), workRows);
    MutationSupport support =
        new MutationSupport(
            new InMemorySupportRepositories.AuditEntries(db),
            new InMemorySupportRepositories.Outbox(db),
            projects);
    inbox = new InMemoryNotificationRepository(db);
    NotificationUseCases notifications =
        new NotificationUseCases(inbox, access, new LoggingNotifier());
    owners = new OwnerUseCases(ownerRows, subModules, projects, access, notifications, support);
    Clock clock = Clock.fixed(TODAY.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    work = new WorkUseCases(workRows, subModules, ownerRows, projects, steps, access, support, clock);
    reminders = new ReminderUseCases(access, projects, ownerRows, workRows, notifications);

    access.insertTenant(
        new Tenancy.Tenant(TENANT, "Azalio", "azalio", Tenancy.TenantStatus.ACTIVE, Instant.now()));
    projectId = UUID.randomUUID();
    projects.insert(
        new Projects.Project(projectId, TENANT, "CR_AUTOMATION", "CR", "", true, false, Instant.now()));
    projects.addConfigValue(projectId, Projects.ConfigList.MODULES, "SBC", 0);
    subModuleId = subModule("5_SIP_FILTER");
    otherSubModuleId = subModule("6_ROUTING");

    managerId = user("Paras");
    bhavnish = user("Bhavnish");
    dhruv = user("Dhruv");
    owners.assign(manager(), Scope.SUB_MODULE, subModuleId, null, bhavnish);
  }

  private UUID subModule(String name) {
    UUID id = UUID.randomUUID();
    subModules.insert(
        new Modules.SubModule(id, projectId, "SBC", name, null, null, null, null, null, Instant.now()));
    return id;
  }

  private UUID user(String name) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(id, TENANT, name.toLowerCase() + "@azalio.io", name, false,
                Tenancy.UserStatus.ACTIVE, null, Instant.now()),
            "hash", null, null));
    return id;
  }

  private Actor manager() {
    return new Actor(managerId, TENANT, "Paras", "paras@azalio.io", false, projectId,
        Set.of(PermissionKey.PROJECT_VIEW, PermissionKey.ASSIGNMENT_MANAGE), Set.of());
  }

  private Actor member(UUID userId, String name) {
    return new Actor(userId, TENANT, name, name.toLowerCase() + "@azalio.io", false, projectId,
        Set.of(PermissionKey.PROJECT_VIEW), Set.of());
  }

  private Actor bhavnishActor() {
    return member(bhavnish, "Bhavnish");
  }

  private WorkUseCases.LogEntry entry(UUID subModule, LocalDate date, String hours) {
    return new WorkUseCases.LogEntry(
        subModule, null, null, date, hours == null ? null : new BigDecimal(hours),
        "Wrote the SIP filter rules", null);
  }

  private void settings(boolean hoursRequired, String maxHours, int window, boolean selfLeave) {
    work.updateSettings(
        manager(),
        new WorkUseCases.SettingsRequest(
            hoursRequired, new BigDecimal(maxHours), window, 3,
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), selfLeave,
            List.of("Leave", "Sick", "Holiday")));
  }

  private int code(ServiceException e) {
    return e.code().status();
  }

  @Nested
  @DisplayName("logging work")
  class Logging {

    @Test
    @DisplayName("an assignee logs a day, hours optional by default")
    void assigneeLogs() {
      work.log(bhavnishActor(), entry(subModuleId, TODAY, null));
      List<Work.Log> logs = workRows.load(projectId, TODAY.minusDays(30)).logs();
      assertEquals(1, logs.size());
      assertEquals(bhavnish, logs.get(0).userId());
      assertNull(logs.get(0).hours());
    }

    @Test
    @DisplayName("logging starts a not-started assignment, so the actual start is recorded")
    void loggingStartsTheAssignment() {
      work.log(bhavnishActor(), entry(subModuleId, TODAY, "2"));
      Owners.Owner row = ownerRows.findByScope(projectId, Scope.SUB_MODULE, subModuleId).get(0);
      assertEquals(Owners.Status.ACTIVE, row.status());
      assertTrue(row.startedAt() != null);
    }

    @Test
    @DisplayName("somebody not assigned cannot log on it; a manager can")
    void onlyAssigned() {
      ServiceException refused =
          assertThrows(ServiceException.class,
              () -> work.log(member(dhruv, "Dhruv"), entry(subModuleId, TODAY, null)));
      assertEquals(403, code(refused));
      work.log(manager(), entry(subModuleId, TODAY, null));
    }

    @Test
    @DisplayName("being assigned on the module is enough")
    void moduleAssignment() {
      UUID moduleId = projects.config(projectId).moduleNamed("SBC").orElseThrow().id();
      owners.assign(manager(), Scope.MODULE, moduleId, null, dhruv);
      work.log(member(dhruv, "Dhruv"), entry(otherSubModuleId, TODAY, null));
    }

    @Test
    @DisplayName("refuses future days and days older than the edit window")
    void dateWindow() {
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.log(bhavnishActor(), entry(subModuleId, TODAY.plusDays(1), null)))));
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.log(bhavnishActor(), entry(subModuleId, TODAY.minusDays(8), null)))));
      work.log(bhavnishActor(), entry(subModuleId, TODAY.minusDays(7), null));
    }

    @Test
    @DisplayName("hours become mandatory when the project says so")
    void hoursRequired() {
      settings(true, "12", 7, true);
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.log(bhavnishActor(), entry(subModuleId, TODAY, null)))));
      work.log(bhavnishActor(), entry(subModuleId, TODAY, "1.5"));
    }

    @Test
    @DisplayName("the daily limit counts every entry that day")
    void dailyLimit() {
      settings(false, "8", 7, true);
      work.log(bhavnishActor(), entry(subModuleId, TODAY, "5"));
      ServiceException over =
          assertThrows(ServiceException.class,
              () -> work.log(bhavnishActor(), entry(subModuleId, TODAY, "4")));
      assertEquals(422, code(over));
      assertTrue(over.getMessage().contains("9 hours"), over.getMessage());
      work.log(bhavnishActor(), entry(subModuleId, TODAY.minusDays(1), "8"));
    }

    @Test
    @DisplayName("a summary is required")
    void summaryRequired() {
      assertThrows(ServiceException.class,
          () -> work.log(bhavnishActor(),
              new WorkUseCases.LogEntry(subModuleId, null, null, TODAY, null, "  ", null)));
    }
  }

  @Nested
  @DisplayName("changing entries")
  class Changing {

    @Test
    @DisplayName("only the author changes an entry, and only inside the window")
    void authorAndWindow() {
      UUID id = work.log(bhavnishActor(), entry(subModuleId, TODAY.minusDays(2), "3"));
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.updateLog(manager(), id, entry(subModuleId, null, "4")))));

      work.updateLog(bhavnishActor(), id,
          new WorkUseCases.LogEntry(subModuleId, null, null, null, new BigDecimal("4"), "Revised", "Waiting on CIQ"));
      Work.Log updated = workRows.findLog(projectId, id).orElseThrow();
      assertEquals(0, new BigDecimal("4").compareTo(updated.hours()));
      assertEquals("Waiting on CIQ", updated.blocker());
      assertEquals(TODAY.minusDays(2), updated.workDate());
    }

    @Test
    @DisplayName("an entry older than the window is a record: its author cannot change or remove it")
    void lockedAfterWindow() {
      UUID id = work.log(bhavnishActor(), entry(subModuleId, TODAY.minusDays(5), null));
      settings(false, "12", 2, true);
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.updateLog(bhavnishActor(), id, entry(subModuleId, null, null)))));
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.deleteLog(bhavnishActor(), id))));
      // A manager may still remove it (a duplicate, the wrong sub-module).
      work.deleteLog(manager(), id);
      assertTrue(workRows.findLog(projectId, id).isEmpty());
    }

    @Test
    @DisplayName("an entry can move to another sub-module the author may log on, and nowhere else")
    void moveSubModule() {
      UUID id = work.log(bhavnishActor(), entry(subModuleId, TODAY, null));
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.updateLog(bhavnishActor(), id, entry(otherSubModuleId, null, null)))));

      owners.assign(manager(), Scope.SUB_MODULE, otherSubModuleId, null, bhavnish);
      work.updateLog(bhavnishActor(), id, entry(otherSubModuleId, null, null));
      assertEquals(otherSubModuleId, workRows.findLog(projectId, id).orElseThrow().subModuleId());
    }

    @Test
    @DisplayName("work on a sub-module split into sub-activities names one of them")
    void subActivityRequired() {
      UUID creation = UUID.randomUUID();
      subModules.insertSubActivity(new Modules.SubActivity(creation, subModuleId, "Creation", 0));
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.log(bhavnishActor(), entry(subModuleId, TODAY, null)))));

      UUID id = work.log(bhavnishActor(),
          new WorkUseCases.LogEntry(subModuleId, creation, null, TODAY, null, "Wrote creation CIQ", null));
      assertEquals(creation, workRows.findLog(projectId, id).orElseThrow().subActivityId());

      UUID stranger = UUID.randomUUID();
      subModules.insertSubActivity(new Modules.SubActivity(stranger, otherSubModuleId, "Deletion", 0));
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.log(bhavnishActor(),
              new WorkUseCases.LogEntry(subModuleId, stranger, null, TODAY, null, "x", null)))));
    }

    @Test
    @DisplayName("somebody else cannot remove your entry")
    void notOthers() {
      UUID id = work.log(bhavnishActor(), entry(subModuleId, TODAY, null));
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.deleteLog(member(dhruv, "Dhruv"), id))));
    }
  }

  @Nested
  @DisplayName("leave")
  class LeaveRules {

    private WorkUseCases.LeaveRequest leave(UUID user, boolean holiday, LocalDate from, LocalDate to, String type) {
      return new WorkUseCases.LeaveRequest(user, holiday, from, to, type, false, "");
    }

    @Test
    @DisplayName("members record their own leave when the project allows it")
    void ownLeave() {
      work.recordLeave(bhavnishActor(), leave(null, false, TODAY, TODAY.plusDays(2), "Leave"));
      assertEquals(1, workRows.leaveOverlapping(projectId, bhavnish, TODAY, TODAY).size());
    }

    @Test
    @DisplayName("and cannot when it does not")
    void selfLeaveOff() {
      settings(false, "12", 7, false);
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.recordLeave(bhavnishActor(), leave(null, false, TODAY, TODAY, "Leave")))));
      work.recordLeave(manager(), leave(bhavnish, false, TODAY, TODAY, "Leave"));
    }

    @Test
    @DisplayName("someone else's leave and holidays need assignment.manage")
    void othersAndHolidays() {
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.recordLeave(bhavnishActor(), leave(dhruv, false, TODAY, TODAY, "Leave")))));
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.recordLeave(bhavnishActor(), leave(null, true, TODAY, TODAY, "Holiday")))));
      work.recordLeave(manager(), leave(null, true, TODAY, TODAY, "Holiday"));
      Work.Leave holiday = workRows.load(projectId, TODAY.minusDays(1)).leave().get(0);
      assertTrue(holiday.isHoliday());
      assertTrue(holiday.appliesTo(dhruv, TODAY));
    }

    @Test
    @DisplayName("the type must be one of the project's, and ranges must make sense")
    void validation() {
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.recordLeave(bhavnishActor(), leave(null, false, TODAY, TODAY, "Vacation")))));
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.recordLeave(bhavnishActor(), leave(null, false, TODAY, TODAY.minusDays(1), "Leave")))));
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.recordLeave(bhavnishActor(),
              new WorkUseCases.LeaveRequest(null, false, TODAY, TODAY.plusDays(1), "Leave", true, "")))));
    }

    @Test
    @DisplayName("overlapping leave for one person is refused")
    void overlap() {
      work.recordLeave(bhavnishActor(), leave(null, false, TODAY, TODAY.plusDays(3), "Leave"));
      assertEquals(409, code(assertThrows(ServiceException.class,
          () -> work.recordLeave(bhavnishActor(), leave(null, false, TODAY.plusDays(2), TODAY.plusDays(5), "Sick")))));
    }

    @Test
    @DisplayName("you can remove your own leave; not someone else's")
    void removal() {
      UUID id = work.recordLeave(bhavnishActor(), leave(null, false, TODAY, TODAY, "Leave"));
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.removeLeave(member(dhruv, "Dhruv"), id))));
      work.removeLeave(bhavnishActor(), id);
      assertTrue(workRows.findLeave(projectId, id).isEmpty());
    }
  }

  @Nested
  @DisplayName("settings")
  class Settings {

    @Test
    @DisplayName("need assignment.manage, and are validated")
    void permissionAndValidation() {
      assertEquals(403, code(assertThrows(ServiceException.class,
          () -> work.updateSettings(bhavnishActor(),
              new WorkUseCases.SettingsRequest(false, BigDecimal.TEN, 7, 3,
                  EnumSet.of(DayOfWeek.MONDAY), true, List.of("Leave"))))));
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.updateSettings(manager(),
              new WorkUseCases.SettingsRequest(false, new BigDecimal("25"), 7, 3,
                  EnumSet.of(DayOfWeek.MONDAY), true, List.of("Leave"))))));
      assertEquals(422, code(assertThrows(ServiceException.class,
          () -> work.updateSettings(manager(),
              new WorkUseCases.SettingsRequest(false, BigDecimal.TEN, 7, 3,
                  EnumSet.of(DayOfWeek.MONDAY), true, List.of(" "))))));

      work.updateSettings(manager(),
          new WorkUseCases.SettingsRequest(true, new BigDecimal("9.5"), 3, 2,
              EnumSet.of(DayOfWeek.SUNDAY, DayOfWeek.MONDAY), false, List.of("Leave", "Leave", "WFH")));
      Work.Settings saved = workRows.settings(projectId);
      assertTrue(saved.hoursRequired());
      assertEquals(List.of("Leave", "WFH"), saved.leaveTypes());
      assertEquals("1,7", saved.workingDaysWire());
    }

    @Test
    @DisplayName("a project that never changed them runs on the defaults")
    void defaults() {
      Work.Settings fresh = workRows.settings(UUID.randomUUID());
      assertEquals(7, fresh.editWindowDays());
      assertEquals(Work.DEFAULT_LEAVE_TYPES, fresh.leaveTypes());
      assertEquals(TODAY.plusDays(1), fresh.nextWorkingDay(TODAY));
      // Friday → Monday.
      assertEquals(LocalDate.of(2027, 1, 18), fresh.nextWorkingDay(LocalDate.of(2027, 1, 15)));
    }
  }

  @Nested
  @DisplayName("due-date reminders")
  class Reminders {

    private void due(UUID user, LocalDate date) {
      owners.assign(
          manager(),
          new OwnerUseCases.Assignment(Scope.SUB_MODULE, otherSubModuleId, null, user, null, date, false));
    }

    private List<Notifications.Notification> of(UUID user) {
      return inbox.inbox(TENANT, user, 50).stream()
          .filter(n -> n.kind() == Notifications.Kind.DUE || n.kind() == Notifications.Kind.OVERDUE)
          .toList();
    }

    @Test
    @DisplayName("due tomorrow is sent once; running again sends nothing")
    void dueOnce() {
      due(dhruv, TODAY.plusDays(1));
      assertEquals(1, reminders.sendDue(TODAY));
      assertEquals(0, reminders.sendDue(TODAY));
      assertEquals(1, of(dhruv).size());
      assertTrue(of(dhruv).get(0).title().startsWith("Due tomorrow"), of(dhruv).get(0).title());
    }

    @Test
    @DisplayName("a Monday deadline is announced on Friday")
    void overTheWeekend() {
      LocalDate friday = LocalDate.of(2027, 1, 15);
      due(dhruv, friday.plusDays(3));
      assertEquals(1, reminders.sendDue(friday));
    }

    @Test
    @DisplayName("overdue is sent once per due date; moving the date arms it again")
    void overdue() {
      due(dhruv, TODAY.minusDays(2));
      assertEquals(1, reminders.sendDue(TODAY));
      assertEquals(0, reminders.sendDue(TODAY.plusDays(1)));
      assertEquals(Notifications.Kind.OVERDUE, of(dhruv).get(0).kind());

      Owners.Owner row = ownerRows.findByScope(projectId, Scope.SUB_MODULE, otherSubModuleId).get(0);
      owners.update(manager(), row.id(), null, false, TODAY.minusDays(1), false, null);
      assertEquals(1, reminders.sendDue(TODAY));
    }

    @Test
    @DisplayName("nothing for done work, far-off dates or undated work")
    void quiet() {
      due(dhruv, TODAY.plusDays(10));
      due(bhavnish, TODAY.minusDays(3));
      Owners.Owner bhavnishRow =
          ownerRows.findByScope(projectId, Scope.SUB_MODULE, otherSubModuleId).stream()
              .filter(o -> o.userId().equals(bhavnish)).findFirst().orElseThrow();
      owners.update(manager(), bhavnishRow.id(), null, false, null, false, Owners.Status.DONE);
      assertEquals(0, reminders.sendDue(TODAY));
    }

    @Test
    @DisplayName("suspended organisations are skipped")
    void suspended() {
      due(dhruv, TODAY.plusDays(1));
      access.updateTenantStatus(TENANT, Tenancy.TenantStatus.SUSPENDED);
      assertEquals(0, reminders.sendDue(TODAY));
    }
  }
}
