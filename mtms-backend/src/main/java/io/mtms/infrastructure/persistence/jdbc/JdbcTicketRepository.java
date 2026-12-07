package io.mtms.infrastructure.persistence.jdbc;

import io.mtms.application.port.TicketData;
import io.mtms.application.port.TicketRepository;
import io.mtms.domain.model.Tickets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Tickets on MySQL: stages, settings, events, and the ticket columns of {@code threads}. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "mysql")
public class JdbcTicketRepository implements TicketRepository {

  private static final RowMapper<Tickets.Stage> STAGE =
      (rs, n) ->
          new Tickets.Stage(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "project_id"),
              rs.getString("label"),
              Tickets.Category.fromWire(rs.getString("category")),
              rs.getInt("order_index"),
              Sql.instant(rs, "archived_at"),
              Sql.instant(rs, "created_at"));

  private static final RowMapper<Tickets.Ticket> TICKET =
      (rs, n) -> {
        int delay = rs.getInt("delay_days");
        Integer delayDays = rs.wasNull() ? null : delay;
        return new Tickets.Ticket(
            Sql.uuid(rs, "id"),
            Sql.uuid(rs, "project_id"),
            rs.getInt("number"),
            Tickets.Type.fromWire(rs.getString("type")),
            Sql.uuid(rs, "stage_id"),
            Sql.uuid(rs, "assignee_id"),
            rs.getString("severity"),
            Sql.date(rs, "due_date"),
            Sql.instant(rs, "resolved_at"),
            delayDays,
            rs.getString("cause"),
            rs.getString("ticket_key"),
            rs.getString("child_req_id"),
            rs.getString("phase"));
      };

  private static final RowMapper<Tickets.Event> EVENT =
      (rs, n) ->
          new Tickets.Event(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "project_id"),
              Sql.uuid(rs, "thread_id"),
              Tickets.EventKind.fromWire(rs.getString("kind")),
              Sql.uuid(rs, "from_stage_id"),
              Sql.uuid(rs, "to_stage_id"),
              rs.getString("what"),
              rs.getString("by_name"),
              Sql.instant(rs, "at"));

  private static final String TICKET_COLUMNS =
      "id, project_id, number, type, stage_id, assignee_id, severity, due_date, resolved_at,"
          + " delay_days, cause, ticket_key, child_req_id, phase";

  private final Db jdbc;

  public JdbcTicketRepository(JdbcTemplate jdbc) {
    this.jdbc = new Db(jdbc);
  }

  @Override
  public TicketData load(UUID projectId) {
    return new TicketData(
        stages(projectId),
        jdbc.query("SELECT " + TICKET_COLUMNS + " FROM threads WHERE project_id = ?", TICKET, projectId),
        jdbc.query("SELECT * FROM ticket_events WHERE project_id = ? ORDER BY at", EVENT, projectId),
        settings(projectId));
  }

  @Override
  public List<Tickets.Stage> stages(UUID projectId) {
    return jdbc.query(
        "SELECT * FROM ticket_stages WHERE project_id = ? ORDER BY order_index, label", STAGE, projectId);
  }

  @Override
  public Optional<Tickets.Stage> findStage(UUID projectId, UUID stageId) {
    return jdbc.query(
            "SELECT * FROM ticket_stages WHERE id = ? AND project_id = ?", STAGE, stageId, projectId)
        .stream()
        .findFirst();
  }

  @Override
  public void insertStage(Tickets.Stage stage) {
    jdbc.update(
        """
        INSERT INTO ticket_stages (id, project_id, label, category, order_index, archived_at, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?)
        """,
        stage.id(),
        stage.projectId(),
        stage.label(),
        stage.category().wire(),
        stage.orderIndex(),
        Sql.timestamp(stage.archivedAt()),
        Sql.timestamp(stage.createdAt()));
  }

  @Override
  public void updateStage(Tickets.Stage stage) {
    jdbc.update(
        """
        UPDATE ticket_stages SET label = ?, category = ?, order_index = ?, archived_at = ?
         WHERE id = ? AND project_id = ?
        """,
        stage.label(),
        stage.category().wire(),
        stage.orderIndex(),
        Sql.timestamp(stage.archivedAt()),
        stage.id(),
        stage.projectId());
  }

  @Override
  public Optional<Tickets.Ticket> find(UUID projectId, UUID threadId) {
    return jdbc.query(
            "SELECT " + TICKET_COLUMNS + " FROM threads WHERE id = ? AND project_id = ?",
            TICKET,
            threadId,
            projectId)
        .stream()
        .findFirst();
  }

  @Override
  public void saveTicket(Tickets.Ticket ticket) {
    jdbc.update(
        """
        UPDATE threads
           SET number = ?, type = ?, stage_id = ?, assignee_id = ?, severity = ?, due_date = ?,
               resolved_at = ?, delay_days = ?, cause = ?, ticket_key = ?, child_req_id = ?, phase = ?
         WHERE id = ? AND project_id = ?
        """,
        ticket.number(),
        ticket.type().wire(),
        ticket.stageId(),
        ticket.assigneeId(),
        ticket.severity(),
        Sql.date(ticket.dueDate()),
        Sql.timestamp(ticket.resolvedAt()),
        ticket.delayDays(),
        ticket.cause(),
        ticket.ticketKey(),
        ticket.childReqId(),
        ticket.phase(),
        ticket.threadId(),
        ticket.projectId());
  }

  @Override
  public int nextNumber(UUID projectId) {
    Integer max =
        jdbc.queryForObject(
            "SELECT COALESCE(MAX(number), 0) FROM threads WHERE project_id = ?", Integer.class, projectId);
    return (max == null ? 0 : max) + 1;
  }

  @Override
  public void insertEvent(Tickets.Event event) {
    jdbc.update(
        """
        INSERT INTO ticket_events (id, project_id, thread_id, kind, from_stage_id, to_stage_id, what,
                                   by_name, at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        event.id(),
        event.projectId(),
        event.threadId(),
        event.kind().wire(),
        event.fromStageId(),
        event.toStageId(),
        event.what() == null ? "" : event.what(),
        event.byName(),
        Sql.timestamp(event.at()));
  }

  @Override
  public Tickets.Settings settings(UUID projectId) {
    return jdbc.query(
            "SELECT * FROM ticket_settings WHERE project_id = ?",
            (rs, n) -> new Tickets.Settings(projectId, Sql.stringList(rs, "delay_causes")),
            projectId)
        .stream()
        .findFirst()
        .orElseGet(() -> Tickets.Settings.defaults(projectId));
  }

  @Override
  public void saveSettings(Tickets.Settings settings, String by) {
    jdbc.update(
        """
        INSERT INTO ticket_settings (project_id, delay_causes, updated_at, updated_by)
        VALUES (?, ?, CURRENT_TIMESTAMP(6), ?)
        ON DUPLICATE KEY UPDATE delay_causes = VALUES(delay_causes), updated_at = VALUES(updated_at),
                                updated_by = VALUES(updated_by)
        """,
        settings.projectId(),
        Sql.jsonArray(settings.delayCauses()),
        by);
  }
}
