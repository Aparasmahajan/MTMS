package io.mtms.application.port;

import io.mtms.domain.model.Work;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The work log, leave and the rules for both, per project. */
public interface WorkRepository {

  /** How far back {@link #load} reaches, in days. */
  int HISTORY_DAYS = 120;

  /** Settings, plus log entries and leave from {@code since} on. */
  WorkData load(UUID projectId, LocalDate since);

  /** This project's settings, or the defaults if it never changed one. */
  Work.Settings settings(UUID projectId);

  void saveSettings(Work.Settings settings, String updatedBy, java.time.Instant at);

  // --- Log -------------------------------------------------------------------

  Optional<Work.Log> findLog(UUID projectId, UUID logId);

  /** One person's entries on one day, for the daily total. */
  List<Work.Log> logsOn(UUID projectId, UUID userId, LocalDate date);

  void insertLog(Work.Log log);

  void updateLog(Work.Log log);

  void deleteLog(UUID logId);

  // --- Leave -----------------------------------------------------------------

  Optional<Work.Leave> findLeave(UUID projectId, UUID leaveId);

  /** Leave for this person (holidays excluded) that touches the given range. */
  List<Work.Leave> leaveOverlapping(UUID projectId, UUID userId, LocalDate from, LocalDate to);

  void insertLeave(Work.Leave leave);

  void deleteLeave(UUID leaveId);
}
