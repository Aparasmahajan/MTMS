package io.mtms.application.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.SnapshotService;
import io.mtms.domain.view.Views;
import io.mtms.infrastructure.cache.InMemorySnapshotCache;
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
  private SnapshotService snapshots;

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
    snapshots =
        new SnapshotService(
            projects, access, new InMemoryNotificationRepository(db), new InMemorySnapshotCache(),
            "https://tms.example/browse");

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

  // --- Stages that follow deliverables ---------------------------------------

  private void columns(String group, String... environments) {
    int order = 0;
    for (String environment : environments) {
      projects.insertColumn(
          new Projects.DeliverableColumn(
              UUID.randomUUID(), projectId, group + "_" + environment, environment.toUpperCase(),
              group + " on " + environment, List.of("notloaded", "loaded"), true, order++,
              environment, group, group.toUpperCase()));
    }
  }

  private void cell(String key, String status, Instant at) {
    subModules.upsertCell(new Modules.Cell(subModuleId, null, key, status, "Dhruv", at));
    projects.bumpRevision(projectId);
  }

  private Views.ProcessStepView step(UUID stageId) {
    return snapshots.of(admin()).subModules().stream()
        .filter(view -> view.id().equals(subModuleId.toString()))
        .findFirst()
        .orElseThrow()
        .process()
        .stream()
        .filter(view -> view.stageId().equals(stageId.toString()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  @DisplayName("a stage following columns moves on its own as the cells are updated")
  void trackedStageFollowsCells() {
    columns("valid", "lab", "prod");
    UUID stage = process.addStage(admin(), "Validation YAML", "", null, List.of("valid_prod", "valid_lab"), null);
    assertEquals(List.of("valid_lab", "valid_prod"), processRows.stages(projectId).get(0).columnKeys());

    assertEquals("not_started", step(stage).status());
    assertTrue(step(stage).tracked());

    cell("valid_lab", "loaded", Instant.parse("2027-01-10T09:00:00Z"));
    assertEquals("in_progress", step(stage).status());

    cell("valid_prod", "loaded", Instant.parse("2027-01-12T09:00:00Z"));
    Views.ProcessStepView done = step(stage);
    assertEquals("done", done.status());
    assertEquals("2027-01-12", done.doneDate());
    assertEquals("Dhruv", done.doneBy());

    cell("valid_prod", "notloaded", Instant.parse("2027-01-13T09:00:00Z"));
    assertEquals("in_progress", step(stage).status());
  }

  @Test
  @DisplayName("on a sub-module with sub-activities, every sub-activity's cell counts")
  void trackedStageReadsSubActivities() {
    columns("exec", "prod");
    UUID stage = process.addStage(admin(), "Execution YAML", "", null, List.of("exec_prod"), null);
    UUID a = UUID.randomUUID();
    UUID b = UUID.randomUUID();
    subModules.insertSubActivity(new Modules.SubActivity(a, subModuleId, "A", 0));
    subModules.insertSubActivity(new Modules.SubActivity(b, subModuleId, "B", 1));

    subModules.upsertCell(new Modules.Cell(subModuleId, a, "exec_prod", "loaded", "Dhruv", Instant.now()));
    projects.bumpRevision(projectId);
    assertEquals("in_progress", step(stage).status());
    subModules.upsertCell(new Modules.Cell(subModuleId, b, "exec_prod", "loaded", "Asha", Instant.now()));
    projects.bumpRevision(projectId);
    assertEquals("done", step(stage).status());
  }

  @Test
  @DisplayName("a tracked stage is not marked by hand, but can be planned, noted and skipped")
  void trackedStageRefusesMarking() {
    columns("valid", "prod");
    UUID stage = process.addStage(admin(), "Validation YAML", "", null, List.of("valid_prod"), null);

    ServiceException refused =
        assertThrows(ServiceException.class, () -> process.update(admin(), subModuleId, stage, status("done")));
    assertEquals(ServiceException.Code.CONFLICT, refused.code());
    assertTrue(refused.getMessage().contains("VALID·PROD"), refused.getMessage());

    process.update(admin(), subModuleId, stage, planned(TODAY.plusDays(3)));
    process.update(admin(), subModuleId, stage, status("skipped"));
    cell("valid_prod", "loaded", Instant.now());
    assertEquals("skipped", step(stage).status());

    process.update(admin(), subModuleId, stage, status("not_started"));
    assertEquals("done", step(stage).status());
    assertEquals(TODAY.plusDays(3).toString(), step(stage).plannedDate());
    assertThrows(
        ServiceException.class, () -> process.update(admin(), subModuleId, stage, status("not_started")));
  }

  @Test
  @DisplayName("linking checks the columns, and unlinking hands the stage back to people")
  void linkingRules() {
    columns("valid", "prod");
    UUID stage = process.addStage(admin(), "Validation YAML", "", null);
    assertEquals(
        ServiceException.Code.VALIDATION_FAILED,
        assertThrows(
                ServiceException.class,
                () -> process.updateStage(admin(), stage, null, null, null, false, null, List.of("nope"), null))
            .code());
    assertEquals(
        ServiceException.Code.FORBIDDEN,
        assertThrows(
                ServiceException.class,
                () ->
                    process.updateStage(
                        member(devId, "Dhruv"), stage, null, null, null, false, null, List.of("valid_prod"), null))
            .code());

    process.updateStage(admin(), stage, null, null, null, false, null, List.of("valid_prod"), null);
    assertTrue(step(stage).tracked());
    assertEquals(
        List.of("valid_prod"),
        snapshots.of(admin()).config().processStages().get(0).columnKeys());

    process.updateStage(admin(), stage, null, null, null, false, null, List.of(), null);
    assertTrue(!step(stage).tracked());
    process.update(member(devId, "Dhruv"), subModuleId, stage, status("done"));
    assertEquals("done", step(stage).status());
  }

  @Test
  @DisplayName("a column whose environment is switched off stops counting")
  void switchedOffColumnIsIgnored() {
    projects.insertEnvironment(projectId, new Projects.Environment("lab", "Lab", "LAB", true), 0);
    columns("valid", "lab");
    UUID stage = process.addStage(admin(), "Validation YAML", "", null, List.of("valid_lab"), null);
    assertTrue(step(stage).tracked());
    projects.setEnvironmentEnabled(projectId, "lab", false);
    projects.bumpRevision(projectId);
    assertTrue(!step(stage).tracked());
    process.update(member(devId, "Dhruv"), subModuleId, stage, status("in_progress"));
  }

  @Test
  @DisplayName("a not-required cell counts as settled for the stage")
  void notRequiredCellSettlesTheStage() {
    columns("valid", "lab", "preprod", "prod");
    UUID stage =
        process.addStage(admin(), "Validation YAML", "", null, List.of("valid_lab", "valid_preprod", "valid_prod"), null);
    cell("valid_lab", "loaded", Instant.parse("2027-01-10T09:00:00Z"));
    cell("valid_preprod", "notrequired", Instant.parse("2027-01-11T09:00:00Z"));
    assertEquals("in_progress", step(stage).status());
    cell("valid_prod", "loaded", Instant.parse("2027-01-12T09:00:00Z"));
    assertEquals("done", step(stage).status());
    assertEquals("2027-01-12", step(stage).doneDate());
  }

  @Test
  @DisplayName("a column not required for the stage moves it but does not hold it back")
  void optionalColumnsOnlyMoveTheStage() {
    columns("valid", "lab", "prod");
    UUID stage =
        process.addStage(
            admin(), "Validation YAML", "", null, List.of("valid_lab", "valid_prod"), List.of("valid_lab"));
    assertEquals(List.of("valid_lab"), processRows.stages(projectId).get(0).optionalKeys());

    cell("valid_lab", "loaded", Instant.parse("2027-01-10T09:00:00Z"));
    assertEquals("in_progress", step(stage).status());
    cell("valid_lab", "notloaded", Instant.parse("2027-01-11T09:00:00Z"));
    cell("valid_prod", "loaded", Instant.parse("2027-01-12T09:00:00Z"));
    assertEquals("done", step(stage).status());

    // Every followed column optional: they all count, or the stage could never finish.
    process.updateStage(admin(), stage, null, null, null, false, null, null, List.of("valid_lab", "valid_prod"));
    assertEquals("in_progress", step(stage).status());

    // Dropping a followed column drops it from the optional ones too.
    process.updateStage(admin(), stage, null, null, null, false, null, List.of("valid_prod"), null);
    assertEquals(List.of("valid_prod"), processRows.stages(projectId).get(0).optionalKeys());
    assertEquals(
        List.of("valid_prod"), snapshots.of(admin()).config().processStages().get(0).optionalColumnKeys());

    assertEquals(
        ServiceException.Code.VALIDATION_FAILED,
        assertThrows(
                ServiceException.class,
                () -> process.updateStage(admin(), stage, null, null, null, false, null, null, List.of("valid_lab")))
            .code());
  }
}
