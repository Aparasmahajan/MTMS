package io.mtms.application.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Process;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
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
import io.mtms.infrastructure.persistence.memory.InMemoryWorkRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Admin-configured process stages, each sub-module's progress on them, and renaming. */
@DisplayName("process stages")
class ProcessStagesTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final LocalDate TODAY = LocalDate.of(2027, 1, 13);

  private InMemoryDatabase db;
  private InMemoryAccessRepository access;
  private InMemoryProcessRepository processRows;
  private InMemoryProjectRepository projects;
  private InMemorySubModuleRepository subModules;
  private OwnerUseCases owners;
  private ProcessUseCases process;
  private SubModuleUseCases modules;

  private UUID projectId;
  private UUID subModuleId;
  private UUID adminId;
  private UUID smeId;
  private UUID devId;
  private UUID outsiderId;
  private UUID smeRole;

  @BeforeEach
  void setUp() {
    db = new InMemoryDatabase();
    access = new InMemoryAccessRepository(db);
    InMemoryOwnerRepository ownerRows = new InMemoryOwnerRepository(db);
    subModules = new InMemorySubModuleRepository(db);
    processRows = new InMemoryProcessRepository(db);
    InMemoryStepRepository steps = new InMemoryStepRepository(db);
    projects =
        new InMemoryProjectRepository(
            db, steps, ownerRows, new InMemoryDiscussionRepository(db),
            new InMemoryWorkRepository(db), processRows);
    MutationSupport support =
        new MutationSupport(
            new InMemorySupportRepositories.AuditEntries(db),
            new InMemorySupportRepositories.Outbox(db),
            projects);
    NotificationUseCases notifications =
        new NotificationUseCases(new InMemoryNotificationRepository(db), access, new LoggingNotifier());
    owners = new OwnerUseCases(ownerRows, subModules, projects, access, notifications, support);
    Clock clock = Clock.fixed(TODAY.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    process = new ProcessUseCases(processRows, subModules, ownerRows, projects, access, support, clock);
    StepUseCases stepUseCases =
        new StepUseCases(steps, projects, subModules, access, ownerRows, notifications, support);
    modules = new SubModuleUseCases(projects, subModules, support, stepUseCases);

    access.insertTenant(
        new Tenancy.Tenant(TENANT, "Azalio", "azalio", Tenancy.TenantStatus.ACTIVE, Instant.now()));
    projectId = UUID.randomUUID();
    projects.insert(
        new Projects.Project(projectId, TENANT, "CR_AUTOMATION", "CR", "", true, false, Instant.now()));
    projects.addConfigValue(projectId, Projects.ConfigList.MODULES, "SBC", 0);
    subModuleId = UUID.randomUUID();
    subModules.insert(
        new Modules.SubModule(
            subModuleId, projectId, "SBC", "5_SIP_FILTER", null, null, null, null, null, Instant.now()));

    adminId = user("Paras");
    smeId = user("Asha");
    devId = user("Dhruv");
    outsiderId = user("Kiran");
    smeRole = UUID.randomUUID();
    access.insertRole(
        new Tenancy.Role(smeRole, TENANT, "sme", "SME", "", "", false, Set.of(), null));
    access.insertMembership(
        new Tenancy.Membership(UUID.randomUUID(), TENANT, smeId, projectId, smeRole, Instant.now()));
    owners.assign(admin(), Scope.SUB_MODULE, subModuleId, null, devId);
  }

  private UUID user(String name) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(id, TENANT, name.toLowerCase() + "@example.test", name, false,
                Tenancy.UserStatus.ACTIVE, null, Instant.now()),
            "hash", null, null));
    return id;
  }

  private Actor admin() {
    return actor(adminId, "Paras",
        Set.of(PermissionKey.PROJECT_VIEW, PermissionKey.PROJECT_CONFIG,
            PermissionKey.ASSIGNMENT_MANAGE, PermissionKey.MODULE_EDIT));
  }

  private Actor actor(UUID id, String name, Set<PermissionKey> permissions) {
    return new Actor(id, TENANT, name, name.toLowerCase() + "@example.test", false, projectId,
        permissions, Set.of());
  }

  private Actor member(UUID id, String name) {
    return actor(id, name, Set.of(PermissionKey.PROJECT_VIEW));
  }

  private ProcessUseCases.ProgressChange status(String status) {
    return new ProcessUseCases.ProgressChange(status, null, false, null, false, null);
  }

  private ProcessUseCases.ProgressChange planned(LocalDate date) {
    return new ProcessUseCases.ProgressChange(null, date, true, null, false, null);
  }

  private Process.Progress progress(UUID stageId) {
    return processRows.findProgress(subModuleId, stageId).orElseThrow();
  }

  @Test
  void onlyProjectConfigMayDefineStages() {
    ServiceException refused =
        assertThrows(
            ServiceException.class,
            () -> process.addStage(member(devId, "Dhruv"), "Validation YAML", "", null));
    assertEquals(ServiceException.Code.FORBIDDEN, refused.code());

    UUID first = process.addStage(admin(), "Requirement done by SME", "", smeRole);
    UUID second = process.addStage(admin(), "  Validation   YAML ", "", null);
    List<Process.Stage> stages = processRows.stages(projectId);
    assertEquals(List.of(first, second), stages.stream().map(Process.Stage::id).toList());
    assertEquals("Validation YAML", stages.get(1).name());
    assertEquals(1, stages.get(1).orderIndex());
  }

  @Test
  void stageNamesAreUniqueIgnoringCase() {
    process.addStage(admin(), "MOP generation", "", null);
    ServiceException clash =
        assertThrows(ServiceException.class, () -> process.addStage(admin(), "mop GENERATION", "", null));
    assertEquals(ServiceException.Code.CONFLICT, clash.code());
  }

  @Test
  void unknownTeamIsRefused() {
    assertThrows(
        ServiceException.class, () -> process.addStage(admin(), "CIQ", "", UUID.randomUUID()));
  }

  @Test
  void reorderNeedsEveryActiveStageOnce() {
    UUID a = process.addStage(admin(), "A", "", null);
    UUID b = process.addStage(admin(), "B", "", null);
    UUID c = process.addStage(admin(), "C", "", null);
    assertThrows(ServiceException.class, () -> process.reorder(admin(), List.of(a, b)));
    process.reorder(admin(), List.of(c, a, b));
    assertEquals(List.of(c, a, b), processRows.stages(projectId).stream().map(Process.Stage::id).toList());
  }

  @Test
  void archivedStageHidesAndRestoresAtTheEnd() {
    UUID a = process.addStage(admin(), "A", "", null);
    UUID b = process.addStage(admin(), "B", "", null);
    process.updateStage(admin(), a, null, null, null, false, true);
    assertEquals(List.of(b), projects.load(TENANT, projectId).orElseThrow().process().activeStages()
        .stream().map(Process.Stage::id).toList());
    assertThrows(
        ServiceException.class,
        () -> process.update(admin(), subModuleId, a, status("done")));

    process.updateStage(admin(), a, null, null, null, false, false);
    assertEquals(List.of(b, a), projects.load(TENANT, projectId).orElseThrow().process().activeStages()
        .stream().map(Process.Stage::id).toList());
  }

  @Test
  void teamStageIsMarkedByThatTeamOnly() {
    UUID stage = process.addStage(admin(), "Requirement done by SME", "", smeRole);

    ServiceException dev =
        assertThrows(
            ServiceException.class,
            () -> process.update(member(devId, "Dhruv"), subModuleId, stage, status("done")));
    assertEquals(ServiceException.Code.FORBIDDEN, dev.code());
    assertTrue(dev.getMessage().contains("SME"));

    process.update(member(smeId, "Asha"), subModuleId, stage, status("done"));
    Process.Progress row = progress(stage);
    assertEquals(Process.Status.DONE, row.status());
    assertEquals(TODAY, row.doneDate());
    assertEquals("Asha", row.doneBy());
  }

  @Test
  void openStageIsMarkedByPeopleOnTheSubModule() {
    UUID stage = process.addStage(admin(), "Development started", "", null);
    process.update(member(devId, "Dhruv"), subModuleId, stage, status("in_progress"));
    assertEquals(Process.Status.IN_PROGRESS, progress(stage).status());

    ServiceException outsider =
        assertThrows(
            ServiceException.class,
            () -> process.update(member(outsiderId, "Kiran"), subModuleId, stage, status("done")));
    assertEquals(ServiceException.Code.FORBIDDEN, outsider.code());

    process.update(
        actor(outsiderId, "Kiran", Set.of(PermissionKey.DELIVERABLE_UPDATE)),
        subModuleId, stage, status("done"));
    assertEquals(Process.Status.DONE, progress(stage).status());
  }

  @Test
  void plannedDatesNeedAssignmentManage() {
    UUID stage = process.addStage(admin(), "CIQ generation done", "", null);
    ServiceException refused =
        assertThrows(
            ServiceException.class,
            () -> process.update(member(devId, "Dhruv"), subModuleId, stage, planned(TODAY)));
    assertEquals(ServiceException.Code.FORBIDDEN, refused.code());

    process.update(admin(), subModuleId, stage, planned(TODAY.minusDays(3)));
    Process.Progress row = progress(stage);
    assertEquals(TODAY.minusDays(3), row.plannedDate());
    assertEquals(3, row.daysLate(TODAY));

    process.update(member(devId, "Dhruv"), subModuleId, stage,
        new ProcessUseCases.ProgressChange("done", null, false, TODAY.minusDays(1), true, "late CIQ"));
    row = progress(stage);
    assertEquals(2, row.daysLate(TODAY));
    assertEquals("late CIQ", row.note());

    process.update(admin(), subModuleId, stage, planned(null));
    assertNull(progress(stage).plannedDate());
    assertEquals(0, progress(stage).daysLate(TODAY));
  }

  @Test
  void doneDateRules() {
    UUID stage = process.addStage(admin(), "Execution YAML", "", null);
    assertThrows(
        ServiceException.class,
        () -> process.update(admin(), subModuleId, stage,
            new ProcessUseCases.ProgressChange("done", null, false, TODAY.plusDays(1), true, null)));
    assertThrows(
        ServiceException.class,
        () -> process.update(admin(), subModuleId, stage,
            new ProcessUseCases.ProgressChange("in_progress", null, false, TODAY, true, null)));
    assertThrows(ServiceException.class, () -> process.update(admin(), subModuleId, stage, status("finished")));

    process.update(admin(), subModuleId, stage, status("done"));
    process.update(admin(), subModuleId, stage, status("in_progress"));
    assertNull(progress(stage).doneDate());
    assertNull(progress(stage).doneBy());
  }

  @Test
  void signedOffSubModuleRefusesChanges() {
    UUID stage = process.addStage(admin(), "MOP generation", "", null);
    Modules.SubModule closed = subModules.find(projectId, subModuleId).orElseThrow();
    subModules.update(
        new Modules.SubModule(
            closed.id(), projectId, closed.moduleName(), closed.name(), null, null, null,
            Instant.now(), "Paras", closed.createdAt()));
    ServiceException refused =
        assertThrows(ServiceException.class, () -> process.update(admin(), subModuleId, stage, status("done")));
    assertEquals(ServiceException.Code.CONFLICT, refused.code());
  }

  @Test
  void changesAreAudited() {
    UUID stage = process.addStage(admin(), "Validation YAML", "", null);
    process.update(admin(), subModuleId, stage, status("done"));
    assertTrue(
        db.audit.stream()
            .anyMatch(
                entry ->
                    "PROCESS".equals(entry.label())
                        && subModuleId.equals(entry.subModuleId())
                        && entry.what().contains("Validation YAML: not started → done")));
  }

  @Test
  void renameKeepsIdentityUnique() {
    UUID other = UUID.randomUUID();
    subModules.insert(
        new Modules.SubModule(other, projectId, "SBC", "6_ROUTING", null, null, null, null, null, Instant.now()));

    modules.setFields(admin(), subModuleId, null, false, null, false, null, false, "5_SIP_FILTER_V2");
    assertEquals("5_SIP_FILTER_V2", subModules.find(projectId, subModuleId).orElseThrow().name());

    ServiceException clash =
        assertThrows(
            ServiceException.class,
            () -> modules.setFields(admin(), subModuleId, null, false, null, false, null, false, "6_ROUTING"));
    assertEquals(ServiceException.Code.CONFLICT, clash.code());

    assertThrows(
        ServiceException.class,
        () -> modules.setFields(member(devId, "Dhruv"), subModuleId, null, false, null, false, null, false, "x"));
    assertThrows(
        ServiceException.class,
        () -> modules.setFields(admin(), subModuleId, null, false, null, false, null, false, "  "));
  }
}
