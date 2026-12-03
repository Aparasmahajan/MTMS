package io.mtms.application.port;

import io.mtms.domain.model.Process;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** One project's process stages and every sub-module's progress on them. */
public record ProcessData(List<Process.Stage> stages, List<Process.Progress> progress) {

  public ProcessData {
    stages = stages == null ? List.of() : stages;
    progress = progress == null ? List.of() : progress;
  }

  public static ProcessData empty() {
    return new ProcessData(List.of(), List.of());
  }

  /** The stages every sub-module shows, in order. */
  public List<Process.Stage> activeStages() {
    return stages.stream()
        .filter(stage -> !stage.isArchived())
        .sorted(Comparator.comparingInt(Process.Stage::orderIndex).thenComparing(Process.Stage::name))
        .toList();
  }

  public Process.Progress progressOf(UUID projectId, UUID subModuleId, UUID stageId) {
    return progress.stream()
        .filter(row -> row.subModuleId().equals(subModuleId) && row.stageId().equals(stageId))
        .findFirst()
        .orElseGet(() -> Process.Progress.blank(projectId, subModuleId, stageId));
  }
}
