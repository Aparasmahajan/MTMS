package io.mtms.application.port;

import io.mtms.domain.model.Process;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Process stages and where each sub-module stands on them. */
public interface ProcessRepository {

  /** Every stage of the project, archived ones included, plus every progress row. */
  ProcessData load(UUID projectId);

  List<Process.Stage> stages(UUID projectId);

  Optional<Process.Stage> findStage(UUID projectId, UUID stageId);

  void insertStage(Process.Stage stage);

  /** Name, description, team, order and archived stamp. */
  void updateStage(Process.Stage stage);

  Optional<Process.Progress> findProgress(UUID subModuleId, UUID stageId);

  /** Inserts or replaces the row for (sub-module, stage). */
  void saveProgress(Process.Progress progress);
}
