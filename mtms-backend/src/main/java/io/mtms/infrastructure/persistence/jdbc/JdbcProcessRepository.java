package io.mtms.infrastructure.persistence.jdbc;

import io.mtms.application.port.ProcessData;
import io.mtms.application.port.ProcessRepository;
import io.mtms.domain.model.Process;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Process stages and progress, on MySQL. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "mysql")
public class JdbcProcessRepository implements ProcessRepository {

  private static final RowMapper<Process.Stage> STAGE =
      (rs, n) ->
          new Process.Stage(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "project_id"),
              rs.getString("name"),
              rs.getString("description"),
              Sql.uuid(rs, "role_id"),
              rs.getInt("order_index"),
              Sql.instant(rs, "archived_at"),
              Sql.instant(rs, "created_at"),
              keys(rs.getString("column_keys")),
              keys(rs.getString("optional_column_keys")));

  private static final RowMapper<Process.Progress> PROGRESS =
      (rs, n) ->
          new Process.Progress(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "project_id"),
              Sql.uuid(rs, "sub_module_id"),
              Sql.uuid(rs, "stage_id"),
              Process.Status.fromWire(rs.getString("status")),
              Sql.date(rs, "planned_date"),
              Sql.date(rs, "done_date"),
              rs.getString("done_by"),
              rs.getString("note"),
              rs.getString("updated_by"),
              Sql.instant(rs, "updated_at"));

  private final Db jdbc;

  public JdbcProcessRepository(JdbcTemplate jdbc) {
    this.jdbc = new Db(jdbc);
  }

  @Override
  public ProcessData load(UUID projectId) {
    return new ProcessData(
        stages(projectId),
        jdbc.query("SELECT * FROM process_progress WHERE project_id = ?", PROGRESS, projectId));
  }

  @Override
  public List<Process.Stage> stages(UUID projectId) {
    return jdbc.query(
        "SELECT * FROM process_stages WHERE project_id = ? ORDER BY order_index, name",
        STAGE,
        projectId);
  }

  @Override
  public Optional<Process.Stage> findStage(UUID projectId, UUID stageId) {
    return jdbc.query(
            "SELECT * FROM process_stages WHERE id = ? AND project_id = ?", STAGE, stageId, projectId)
        .stream()
        .findFirst();
  }

  @Override
  public void insertStage(Process.Stage stage) {
    jdbc.update(
        """
        INSERT INTO process_stages (id, project_id, name, description, role_id, order_index,
                                    archived_at, created_at, column_keys,
                                    optional_column_keys)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        stage.id(),
        stage.projectId(),
        stage.name(),
        stage.description(),
        stage.roleId(),
        stage.orderIndex(),
        Sql.timestamp(stage.archivedAt()),
        Sql.timestamp(stage.createdAt()),
        String.join(",", stage.columnKeys()),
        String.join(",", stage.optionalKeys()));
  }

  @Override
  public void updateStage(Process.Stage stage) {
    jdbc.update(
        """
        UPDATE process_stages
           SET name = ?, description = ?, role_id = ?, order_index = ?, archived_at = ?,
               column_keys = ?, optional_column_keys = ?
         WHERE id = ? AND project_id = ?
        """,
        stage.name(),
        stage.description(),
        stage.roleId(),
        stage.orderIndex(),
        Sql.timestamp(stage.archivedAt()),
        String.join(",", stage.columnKeys()),
        String.join(",", stage.optionalKeys()),
        stage.id(),
        stage.projectId());
  }

  @Override
  public Optional<Process.Progress> findProgress(UUID subModuleId, UUID stageId) {
    return jdbc.query(
            "SELECT * FROM process_progress WHERE sub_module_id = ? AND stage_id = ?",
            PROGRESS,
            subModuleId,
            stageId)
        .stream()
        .findFirst();
  }

  @Override
  public void saveProgress(Process.Progress progress) {
    jdbc.update(
        """
        INSERT INTO process_progress (id, project_id, sub_module_id, stage_id, status,
                                      planned_date, done_date, done_by, note, updated_by, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON DUPLICATE KEY UPDATE
          status = VALUES(status), planned_date = VALUES(planned_date),
          done_date = VALUES(done_date), done_by = VALUES(done_by), note = VALUES(note),
          updated_by = VALUES(updated_by), updated_at = VALUES(updated_at)
        """,
        progress.id(),
        progress.projectId(),
        progress.subModuleId(),
        progress.stageId(),
        progress.status().wire(),
        Sql.date(progress.plannedDate()),
        Sql.date(progress.doneDate()),
        progress.doneBy(),
        progress.note() == null ? "" : progress.note(),
        progress.updatedBy(),
        Sql.timestamp(progress.updatedAt()));
  }

  private static List<String> keys(String stored) {
    if (stored == null || stored.isBlank()) {
      return List.of();
    }
    return java.util.Arrays.stream(stored.split(",")).map(String::trim).filter(key -> !key.isEmpty()).toList();
  }
}
