package io.mtms.application.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Who works on what, for which team, by when. */
@DisplayName("assignments")
class AssignmentsTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final LocalDate START = LocalDate.of(2027, 1, 4);
  private static final LocalDate DUE = LocalDate.of(2027, 1, 15);

  private InMemoryDatabase db;
  private InMemoryAccessRepository access;
  private InMemoryOwnerRepository ownerRows;
  private InMemorySubModuleRepository subModules;
  private InMemoryProjectRepository projects;
  private InMemoryNotificationRepository inbox;
  private OwnerUseCases owners;
  private SubModuleUseCases subModuleUseCases;

  private UUID projectId;
  private UUID moduleId;
  private UUID subModuleId;
  private UUID devRoleId;
  private UUID managerId;
  private UUID bhavnish;
  private UUID dhruv;

  @BeforeEach
  void setUp() {
    db = new InMemoryDatabase();
    access = new InMemoryAccessRepository(db);
    ownerRows = new InMemoryOwnerRepository(db);
    subModules = new InMemorySubModuleRepository(db);
    InMemoryStepRepository steps = new InMemoryStepRepository(db);
    projects =
        new InMemoryProjectRepository(db, steps, ownerRows, new InMemoryDiscussionRepository(db));
    MutationSupport support =
        new MutationSupport(
            new InMemorySupportRepositories.AuditEntries(db),
            new InMemorySupportRepositories.Outbox(db),
            projects);
    inbox = new InMemoryNotificationRepository(db);
    NotificationUseCases notifications =
        new NotificationUseCases(inbox, access, new LoggingNotifier());
    owners = new OwnerUseCases(ownerRows, subModules, projects, access, notifications, support);
    StepUseCases stepUseCases =
        new StepUseCases(steps, projects, subModules, access, ownerRows, notifications, support);
    subModuleUseCases =
        new SubModuleUseCases(projects, subModules, support, stepUseCases, owners);

    projectId = UUID.randomUUID();
    projects.insert(
        new Projects.Project(projectId, TENANT, "CR_AUTOMATION", "CR", "", true, false, Instant.now()));
    projects.addConfigValue(projectId, Projects.ConfigList.MODULES, "SBC", 0);
    moduleId = projects.config(projectId).moduleNamed("SBC").orElseThrow().id();
    subModuleId = subModule("5_SIP_FILTER");

    devRoleId = UUID.randomUUID();
    access.insertRole(
        new Tenancy.Role(devRoleId, TENANT, "dev", "Developer", "", "", true,
            Set.of(PermissionKey.PROJECT_VIEW)));

    managerId = user("Paras");
    bhavnish = user("Bhavnish");
    dhruv = user("Dhruv");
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
        Set.of(PermissionKey.PROJECT_VIEW, PermissionKey.ASSIGNMENT_MANAGE,
            PermissionKey.MODULE_CREATE),
        Set.of());
  }

  /** Somebody who can see the project and nothing else. */
  private Actor member(UUID userId, String name) {
    return new Actor(userId, TENANT, name, name.toLowerCase() + "@azalio.io", false, projectId,
        Set.of(PermissionKey.PROJECT_VIEW), Set.of());
  }

  private UUID assignDev(Scope scope, UUID scopeId, UUID userId, boolean cascade) {
    return owners.assign(
        manager(),
        new OwnerUseCases.Assignment(scope, scopeId, devRoleId, userId, START, DUE, cascade));
  }

  private List<Owners.Owner> on(Scope scope, UUID scopeId) {
    return ownerRows.findByScope(projectId, scope, scopeId);
  }

  @Nested
  @DisplayName("assigning")
  class Assigning {

    @Test
    @DisplayName("two developers on one sub-module are two rows, each with their own dates")
    void severalPeoplePerTeam() {
      assignDev(Scope.SUB_MODULE, subModuleId, bhavnish, false);
      UUID second =
          owners.assign(
              manager(),
              new OwnerUseCases.Assignment(Scope.SUB_MODULE, subModuleId, devRoleId, dhruv,
                  null, LocalDate.of(2027, 2, 1), false));

      List<Owners.Owner> rows = on(Scope.SUB_MODULE, subModuleId);
      assertEquals(2, rows.size());
      Owners.Owner dhruvs = rows.stream().filter(r -> r.id().equals(second)).findFirst().orElseThrow();
      assertNull(dhruvs.plannedStart());
      assertEquals(LocalDate.of(2027, 2, 1), dhruvs.dueDate());
      assertEquals(Owners.Status.NOT_STARTED, dhruvs.status());
    }

    @Test
    @DisplayName("a due date before the planned start is refused")
    void dateOrder() {
      assertThrows(
          ServiceException.class,
          () ->
              owners.assign(
                  manager(),
                  new OwnerUseCases.Assignment(Scope.SUB_MODULE, subModuleId, devRoleId, bhavnish,
                      DUE, START, false)));
      assertTrue(on(Scope.SUB_MODULE, subModuleId).isEmpty());
    }

    @Test
    @DisplayName("needs assignment.manage")
    void needsPermission() {
      ServiceException refused =
          assertThrows(
              ServiceException.class,
              () ->
                  owners.assign(
                      member(bhavnish, "Bhavnish"),
                      new OwnerUseCases.Assignment(Scope.SUB_MODULE, subModuleId, devRoleId,
                          dhruv, null, null, false)));
      assertEquals(ServiceException.Code.FORBIDDEN, refused.code());
    }

    @Test
    @DisplayName("refuses something that is not in this project")
    void refusesUnknownScope() {
      assertThrows(
          ServiceException.class, () -> assignDev(Scope.SUB_MODULE, UUID.randomUUID(), dhruv, false));
      assertThrows(
          ServiceException.class, () -> assignDev(Scope.MODULE, UUID.randomUUID(), dhruv, false));
    }

    @Test
    @DisplayName("tells the person they were assigned, and nobody else")
    void notifiesTheAssignee() {
      assignDev(Scope.SUB_MODULE, subModuleId, bhavnish, false);

      List<Notifications.Notification> theirs = inbox.inbox(TENANT, bhavnish, 10);
      assertEquals(1, theirs.size());
      assertEquals(Notifications.Kind.ASSIGNED, theirs.get(0).kind());
      assertEquals("/sub-modules/" + subModuleId, theirs.get(0).link());
      assertTrue(inbox.inbox(TENANT, managerId, 10).isEmpty());
    }
  }

  @Nested
  @DisplayName("on a module, with cascade")
  class Cascading {

    @Test
    @DisplayName("lands on every sub-module already on the module")
    void existingSubModules() {
      UUID second = subModule("128_TGRP");
      assignDev(Scope.MODULE, moduleId, bhavnish, true);

      assertEquals(1, on(Scope.SUB_MODULE, subModuleId).size());
      assertEquals(1, on(Scope.SUB_MODULE, second).size());
      assertEquals(DUE, on(Scope.SUB_MODULE, second).get(0).dueDate());
      assertTrue(on(Scope.MODULE, moduleId).get(0).cascadeDown());
    }

    @Test
    @DisplayName("lands on a sub-module created later")
    void laterSubModules() {
      assignDev(Scope.MODULE, moduleId, bhavnish, true);

      UUID created = subModuleUseCases.create(manager(), "SBC", "NEW_ONE", null);

      List<Owners.Owner> rows = on(Scope.SUB_MODULE, created);
      assertEquals(1, rows.size());
      assertEquals(bhavnish, rows.get(0).userId());
      assertEquals(devRoleId, rows.get(0).roleId());
    }

    @Test
    @DisplayName("without cascade, a module assignment stays on the module")
    void noCascade() {
      assignDev(Scope.MODULE, moduleId, bhavnish, false);
      UUID created = subModuleUseCases.create(manager(), "SBC", "NEW_ONE", null);

      assertTrue(on(Scope.SUB_MODULE, subModuleId).isEmpty());
      assertTrue(on(Scope.SUB_MODULE, created).isEmpty());
    }

    @Test
    @DisplayName("does not duplicate somebody already there for that team")
    void noDuplicates() {
      assignDev(Scope.SUB_MODULE, subModuleId, bhavnish, false);
      assignDev(Scope.MODULE, moduleId, bhavnish, true);

      assertEquals(1, on(Scope.SUB_MODULE, subModuleId).size());
    }

    @Test
    @DisplayName("is refused anywhere but a module")
    void onlyModules() {
      assertThrows(
          ServiceException.class, () -> assignDev(Scope.SUB_MODULE, subModuleId, bhavnish, true));
    }
  }

  @Nested
  @DisplayName("updating")
  class Updating {

    @Test
    @DisplayName("the assignee may move their own status, and the stamps follow")
    void assigneeMovesStatus() {
      UUID row = assignDev(Scope.SUB_MODULE, subModuleId, bhavnish, false);
      Actor self = member(bhavnish, "Bhavnish");

      owners.update(self, row, null, false, null, false, Owners.Status.ACTIVE);
      Owners.Owner active = ownerRows.find(projectId, row).orElseThrow();
      assertNotNull(active.startedAt());
      assertNull(active.finishedAt());

      owners.update(self, row, null, false, null, false, Owners.Status.DONE);
      Owners.Owner done = ownerRows.find(projectId, row).orElseThrow();
      assertEquals(active.startedAt(), done.startedAt());
      assertNotNull(done.finishedAt());

      owners.update(self, row, null, false, null, false, Owners.Status.ACTIVE);
      Owners.Owner reopened = ownerRows.find(projectId, row).orElseThrow();
      assertNull(reopened.finishedAt(), "reopening clears the finish");
      assertEquals(active.startedAt(), reopened.startedAt(), "but keeps when work first started");
    }

    @Test
    @DisplayName("somebody else may not move it without assignment.manage")
    void othersMayNot() {
      UUID row = assignDev(Scope.SUB_MODULE, subModuleId, bhavnish, false);
      assertThrows(
          ServiceException.class,
          () -> owners.update(member(dhruv, "Dhruv"), row, null, false, null, false,
              Owners.Status.DONE));
      assertEquals(Owners.Status.NOT_STARTED, ownerRows.find(projectId, row).orElseThrow().status());
    }

    @Test
    @DisplayName("the assignee may not change their own dates")
    void assigneeMayNotMoveDates() {
      UUID row = assignDev(Scope.SUB_MODULE, subModuleId, bhavnish, false);
      assertThrows(
          ServiceException.class,
          () -> owners.update(member(bhavnish, "Bhavnish"), row, null, false,
              LocalDate.of(2027, 6, 1), false, null));
      assertEquals(DUE, ownerRows.find(projectId, row).orElseThrow().dueDate());
    }

    @Test
    @DisplayName("a manager can clear a date, and the order rule still holds")
    void managerDates() {
      UUID row = assignDev(Scope.SUB_MODULE, subModuleId, bhavnish, false);
      owners.update(manager(), row, null, true, null, false, null);
      assertNull(ownerRows.find(projectId, row).orElseThrow().plannedStart());

      assertThrows(
          ServiceException.class,
          () -> owners.update(manager(), row, LocalDate.of(2027, 3, 1), false, null, false, null));
    }
  }

  @Test
  @DisplayName("overdue means past the due date and not done")
  void overdue() {
    Owners.Owner row =
        new Owners.Owner(UUID.randomUUID(), projectId, Scope.SUB_MODULE, subModuleId, devRoleId,
            bhavnish, Instant.now(), START, DUE, Owners.Status.ACTIVE, null, null, false);
    assertFalse(row.isOverdue(DUE));
    assertTrue(row.isOverdue(DUE.plusDays(1)));
    assertFalse(row.withStatus(Owners.Status.DONE, Instant.now()).isOverdue(DUE.plusDays(1)));
  }
}
