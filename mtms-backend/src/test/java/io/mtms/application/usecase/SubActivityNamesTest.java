package io.mtms.application.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Projects;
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
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Found by clicking through the sub-module screen: renaming "Addition" to "Modification" when a
 * "Modification" already existed answered 200, and the matrix then had two rows nobody could
 * tell apart. Adding a duplicate was not refused either.
 */
@DisplayName("sub-activity names")
class SubActivityNamesTest {

  private static final UUID TENANT = UUID.randomUUID();

  private InMemorySubModuleRepository subModules;
  private SubModuleUseCases useCases;
  private UUID projectId;
  private UUID subModuleId;
  private Actor editor;

  @BeforeEach
  void setUp() {
    InMemoryDatabase db = new InMemoryDatabase();
    InMemoryStepRepository steps = new InMemoryStepRepository(db);
    subModules = new InMemorySubModuleRepository(db);
    InMemoryAccessRepository access = new InMemoryAccessRepository(db);
    InMemoryProjectRepository projects =
        new InMemoryProjectRepository(
            db, steps, new InMemoryOwnerRepository(db), new InMemoryDiscussionRepository(db));
    MutationSupport support =
        new MutationSupport(
            new InMemorySupportRepositories.AuditEntries(db),
            new InMemorySupportRepositories.Outbox(db),
            projects);
    StepUseCases stepUseCases =
        new StepUseCases(
            steps,
            projects,
            subModules,
            access,
            new InMemoryOwnerRepository(db),
            new NotificationUseCases(
                new InMemoryNotificationRepository(db),
                access,
                new io.mtms.infrastructure.notify.LoggingNotifier()),
            support);
    useCases = new SubModuleUseCases(projects, subModules, support, stepUseCases);

    projectId = UUID.randomUUID();
    projects.insert(
        new Projects.Project(projectId, TENANT, "CR_AUTOMATION", "CR", "", true, false, Instant.now()));
    subModuleId = UUID.randomUUID();
    subModules.insert(
        new Modules.SubModule(
            subModuleId, projectId, "SBC", "5_SIP_FILTER", null, null, null, null, null, Instant.now()));

    editor =
        new Actor(
            UUID.randomUUID(), TENANT, "Anand", "anand@azalio.io", false, projectId,
            Set.of(PermissionKey.PROJECT_VIEW, PermissionKey.MODULE_EDIT), Set.of());
  }

  @Test
  @DisplayName("adding a name already on the sub-module is refused, whatever its case")
  void addDuplicate() {
    useCases.addSubActivity(editor, subModuleId, "Deletion");

    ServiceException refused =
        assertThrows(
            ServiceException.class,
            () -> useCases.addSubActivity(editor, subModuleId, "  deletion "));
    assertEquals(409, refused.code().status());
    assertEquals(1, subModules.subActivities(subModuleId).size());
  }

  @Test
  @DisplayName("renaming onto another sub-activity's name is refused")
  void renameOntoAnother() {
    useCases.addSubActivity(editor, subModuleId, "Modification");
    UUID addition = useCases.addSubActivity(editor, subModuleId, "Addition");

    assertThrows(
        ServiceException.class,
        () -> useCases.renameSubActivity(editor, subModuleId, addition, "Modification"));
    assertEquals(
        "Addition",
        subModules.subActivity(subModuleId, addition).orElseThrow().name());
  }

  @Test
  @DisplayName("renaming to its own name in a different case is allowed, and the name is trimmed")
  void renameSelf() {
    UUID addition = useCases.addSubActivity(editor, subModuleId, "Addition");

    useCases.renameSubActivity(editor, subModuleId, addition, "  ADDITION ");

    assertEquals("ADDITION", subModules.subActivity(subModuleId, addition).orElseThrow().name());
  }
}
