package io.mtms.application.port;

import io.mtms.domain.model.Work;
import java.util.List;

/**
 * One project's work log, leave and settings, as the projection needs them.
 *
 * <p>Bounded by date: the log and leave reach back {@link WorkRepository#HISTORY_DAYS} days.
 * Older entries stay in storage; nothing on screen looks further back than that, and a project a
 * year old should not ship its whole log with every snapshot.
 */
public record WorkData(Work.Settings settings, List<Work.Log> logs, List<Work.Leave> leave) {

  public WorkData {
    settings = settings == null ? Work.Settings.defaults(null) : settings;
    logs = logs == null ? List.of() : logs;
    leave = leave == null ? List.of() : leave;
  }

  public static WorkData empty() {
    return new WorkData(null, List.of(), List.of());
  }
}
