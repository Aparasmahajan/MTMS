package io.mtms.infrastructure.persistence.memory;

import io.mtms.application.port.ProcessData;
import io.mtms.application.port.ProcessRepository;
import io.mtms.domain.model.Process;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/** Process stages and progress, over {@link InMemoryDatabase}. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "memory", matchIfMissing = true)
public class InMemoryProcessRepository implements ProcessRepository {

  private final InMemoryDatabase db;

  public InMemoryProcessRepository(InMemoryDatabase db) {
    this.db = db;
  }

  @Override
  public ProcessData load(UUID projectId) {
    return new ProcessData(
        stages(projectId),
        db.processProgress.stream().filter(row -> row.projectId().equals(projectId)).toList());
  }

  @Override
  public List<Process.Stage> stages(UUID projectId) {
    return db.processStages.stream()
        .filter(stage -> stage.projectId().equals(projectId))
        .sorted(Comparator.comparingInt(Process.Stage::orderIndex).thenComparing(Process.Stage::name))
        .toList();
  }

  @Override
  public Optional<Process.Stage> findStage(UUID projectId, UUID stageId) {
    return db.processStages.stream()
        .filter(stage -> stage.id().equals(stageId) && stage.projectId().equals(projectId))
        .findFirst();
  }

  @Override
  public void insertStage(Process.Stage stage) {
    db.processStages.add(stage);
  }

  @Override
  public void updateStage(Process.Stage stage) {
    db.processStages.replaceAll(existing -> existing.id().equals(stage.id()) ? stage : existing);
  }

  @Override
  public Optional<Process.Progress> findProgress(UUID subModuleId, UUID stageId) {
    return db.processProgress.stream()
        .filter(row -> row.subModuleId().equals(subModuleId) && row.stageId().equals(stageId))
        .findFirst();
  }

  @Override
  public void saveProgress(Process.Progress progress) {
    db.processProgress.removeIf(
        row -> row.subModuleId().equals(progress.subModuleId()) && row.stageId().equals(progress.stageId()));
    db.processProgress.add(progress);
  }
}
