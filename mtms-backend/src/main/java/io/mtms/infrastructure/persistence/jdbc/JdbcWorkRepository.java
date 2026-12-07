package io.mtms.infrastructure.persistence.jdbc;

import io.mtms.application.port.WorkData;
import io.mtms.application.port.WorkRepository;
import io.mtms.domain.model.Work;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** The work log, leave and their settings, on MySQL. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "mysql")
public class JdbcWorkRepository implements WorkRepository {

  private static final RowMapper<Work.Log> LOG =
      (rs, n) ->
          new Work.Log(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "project_id"),
              Sql.uuid(rs, "user_id"),
              Sql.uuid(rs, "sub_module_id"),
              Sql.uuid(rs, "sub_activity_id"),
              Sql.uuid(rs, "step_entry_id"),
              Sql.date(rs, "work_date"),
              rs.getBigDecimal("hours"),
              rs.getString("summary"),
              rs.getString("blocker"),
              Sql.instant(rs, "created_at"),
              Sql.instant(rs, "updated_at"));

  private static final RowMapper<Work.Leave> LEAVE =
      (rs, n) ->
          new Work.Leave(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "project_id"),
              Sql.uuid(rs, "user_id"),
              Sql.date(rs, "start_date"),
              Sql.date(rs, "end_date"),
              rs.getString("leave_type"),
              rs.getBoolean("half_day"),
              rs.getString("note"),
              rs.getString("created_by"),
              Sql.instant(rs, "created_at"));

  private static final RowMapper<Work.Settings> SETTINGS =
      (rs, n) ->
          new Work.Settings(
              Sql.uuid(rs, "project_id"),
              rs.getBoolean("hours_required"),
              rs.getBigDecimal("max_hours_per_day"),
              rs.getInt("edit_window_days"),
              rs.getInt("quiet_after_days"),
              Work.Settings.parseWorkingDays(rs.getString("working_days")),
              rs.getBoolean("self_leave"),
              Sql.stringList(rs, "leave_types"));

  private final Db jdbc;

  public JdbcWorkRepository(JdbcTemplate jdbc) {
    this.jdbc = new Db(jdbc);
  }

  @Override
  public WorkData load(UUID projectId, LocalDate since) {
    return new WorkData(
        settings(projectId),
        jdbc.query(
            "SELECT * FROM work_logs WHERE project_id = ? AND work_date >= ?"
                + " ORDER BY work_date DESC, created_at DESC",
            LOG,
            projectId,
            Sql.date(since)),
        jdbc.query(
            "SELECT * FROM leave_entries WHERE project_id = ? AND end_date >= ?"
                + " ORDER BY start_date",
            LEAVE,
            projectId,
            Sql.date(since)));
  }

  @Override
  public Work.Settings settings(UUID projectId) {
    return jdbc.query("SELECT * FROM work_settings WHERE project_id = ?", SETTINGS, projectId)
        .stream()
        .findFirst()
        .orElseGet(() -> Work.Settings.defaults(projectId));
  }

  @Override
  public void saveSettings(Work.Settings settings, String updatedBy, Instant at) {
    jdbc.update(
        """
        INSERT INTO work_settings (project_id, hours_required, max_hours_per_day, edit_window_days,
                                   quiet_after_days, working_days, self_leave, leave_types,
                                   updated_at, updated_by)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON DUPLICATE KEY UPDATE
          hours_required = VALUES(hours_required), max_hours_per_day = VALUES(max_hours_per_day),
          edit_window_days = VALUES(edit_window_days), quiet_after_days = VALUES(quiet_after_days),
          working_days = VALUES(working_days), self_leave = VALUES(self_leave),
          leave_types = VALUES(leave_types), updated_at = VALUES(updated_at),
          updated_by = VALUES(updated_by)
        """,
        settings.projectId(),
        settings.hoursRequired(),
        settings.maxHoursPerDay(),
        settings.editWindowDays(),
        settings.quietAfterDays(),
        settings.workingDaysWire(),
        settings.selfLeave(),
        Sql.jsonArray(settings.leaveTypes()),
        Sql.timestamp(at),
        updatedBy);
  }

  @Override
  public Optional<Work.Log> findLog(UUID projectId, UUID logId) {
    return jdbc.query("SELECT * FROM work_logs WHERE id = ? AND project_id = ?", LOG, logId, projectId)
        .stream()
        .findFirst();
  }

  @Override
  public List<Work.Log> logsOn(UUID projectId, UUID userId, LocalDate date) {
    return jdbc.query(
        "SELECT * FROM work_logs WHERE project_id = ? AND user_id = ? AND work_date = ?",
        LOG,
        projectId,
        userId,
        Sql.date(date));
  }

  @Override
  public void insertLog(Work.Log log) {
    jdbc.update(
        """
        INSERT INTO work_logs (id, project_id, user_id, sub_module_id, sub_activity_id,
                               step_entry_id, work_date, hours, summary, blocker, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        log.id(),
        log.projectId(),
        log.userId(),
        log.subModuleId(),
        log.subActivityId(),
        log.stepEntryId(),
        Sql.date(log.workDate()),
        log.hours(),
        log.summary(),
        log.blocker(),
        Sql.timestamp(log.createdAt()));
  }

  @Override
  public void updateLog(Work.Log log) {
    jdbc.update(
        """
        UPDATE work_logs
           SET sub_module_id = ?, sub_activity_id = ?, step_entry_id = ?, work_date = ?, hours = ?,
               summary = ?, blocker = ?, updated_at = ?
         WHERE id = ? AND project_id = ?
        """,
        log.subModuleId(),
        log.subActivityId(),
        log.stepEntryId(),
        Sql.date(log.workDate()),
        log.hours(),
        log.summary(),
        log.blocker(),
        Sql.timestamp(log.updatedAt()),
        log.id(),
        log.projectId());
  }

  @Override
  public void deleteLog(UUID logId) {
    jdbc.update("DELETE FROM work_logs WHERE id = ?", logId);
  }

  @Override
  public Optional<Work.Leave> findLeave(UUID projectId, UUID leaveId) {
    return jdbc.query(
            "SELECT * FROM leave_entries WHERE id = ? AND project_id = ?", LEAVE, leaveId, projectId)
        .stream()
        .findFirst();
  }

  @Override
  public List<Work.Leave> leaveOverlapping(
      UUID projectId, UUID userId, LocalDate from, LocalDate to) {
    return jdbc.query(
        """
        SELECT * FROM leave_entries
         WHERE project_id = ? AND user_id = ? AND start_date <= ? AND end_date >= ?
        """,
        LEAVE,
        projectId,
        userId,
        Sql.date(to),
        Sql.date(from));
  }

  @Override
  public void insertLeave(Work.Leave leave) {
    jdbc.update(
        """
        INSERT INTO leave_entries (id, project_id, user_id, start_date, end_date, leave_type,
                                   half_day, note, created_by, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        leave.id(),
        leave.projectId(),
        leave.userId(),
        Sql.date(leave.startDate()),
        Sql.date(leave.endDate()),
        leave.type(),
        leave.halfDay(),
        leave.note(),
        leave.createdBy(),
        Sql.timestamp(leave.createdAt()));
  }

  @Override
  public void deleteLeave(UUID leaveId) {
    jdbc.update("DELETE FROM leave_entries WHERE id = ?", leaveId);
  }
}
