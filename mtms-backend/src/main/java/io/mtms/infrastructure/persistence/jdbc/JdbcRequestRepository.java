package io.mtms.infrastructure.persistence.jdbc;

import io.mtms.application.port.RequestRepository;
import io.mtms.domain.model.Requests;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Requests and their replies, on MySQL. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "mysql")
public class JdbcRequestRepository implements RequestRepository {

  private static final RowMapper<Requests.Request> REQUEST =
      (rs, n) ->
          new Requests.Request(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "tenant_id"),
              Sql.uuid(rs, "project_id"),
              Requests.Kind.fromWire(rs.getString("kind")).orElse(Requests.Kind.NOTE),
              Sql.uuid(rs, "subject_user_id"),
              rs.getString("note"),
              Sql.date(rs, "due_date"),
              share(rs),
              Requests.Status.fromWire(rs.getString("status")).orElse(Requests.Status.OPEN),
              Sql.uuid(rs, "raised_by_id"),
              rs.getString("raised_by"),
              Sql.instant(rs, "raised_at"),
              rs.getString("status_by"),
              Sql.instant(rs, "status_at"));

  private static final RowMapper<Requests.Comment> COMMENT =
      (rs, n) ->
          new Requests.Comment(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "request_id"),
              Sql.uuid(rs, "author_id"),
              rs.getString("author"),
              rs.getString("body"),
              Sql.instant(rs, "created_at"));

  private static Requests.Share share(java.sql.ResultSet rs) throws java.sql.SQLException {
    UUID forProject = Sql.uuid(rs, "share_project_id");
    return forProject == null
        ? null
        : new Requests.Share(
            forProject, rs.getInt("share_percent"), Sql.date(rs, "share_from"), Sql.date(rs, "share_to"));
  }

  private final Db jdbc;

  public JdbcRequestRepository(JdbcTemplate jdbc) {
    this.jdbc = new Db(jdbc);
  }

  @Override
  public void insert(Requests.Request r) {
    jdbc.update(
        """
        INSERT INTO resource_requests (id, tenant_id, project_id, kind, subject_user_id, note,
                                       due_date, share_project_id, share_percent, share_from,
                                       share_to, status, raised_by_id, raised_by, raised_at,
                                       status_by, status_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        r.id(), r.tenantId(), r.projectId(), r.kind().wire(), r.subjectUserId(), r.note(),
        Sql.date(r.dueDate()),
        r.share() == null ? null : r.share().forProjectId(),
        r.share() == null ? null : r.share().percent(),
        r.share() == null ? null : Sql.date(r.share().fromDate()),
        r.share() == null ? null : Sql.date(r.share().toDate()),
        r.status().wire(), r.raisedById(), r.raisedBy(), r.raisedAt(), r.statusBy(), r.statusAt());
  }

  @Override
  public Optional<Requests.Request> find(UUID tenantId, UUID requestId) {
    return jdbc.query(
            "SELECT * FROM resource_requests WHERE id = ? AND tenant_id = ?",
            REQUEST, requestId, tenantId)
        .stream()
        .findFirst();
  }

  @Override
  public List<Requests.Request> byTenant(UUID tenantId) {
    return jdbc.query(
        "SELECT * FROM resource_requests WHERE tenant_id = ? ORDER BY raised_at DESC",
        REQUEST, tenantId);
  }

  @Override
  public List<Requests.Request> byProject(UUID tenantId, UUID projectId) {
    return jdbc.query(
        "SELECT * FROM resource_requests WHERE tenant_id = ?"
            + " AND (project_id = ? OR share_project_id = ?) ORDER BY raised_at DESC",
        REQUEST, tenantId, projectId, projectId);
  }

  @Override
  public int openOn(UUID tenantId, UUID projectId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM resource_requests WHERE tenant_id = ? AND project_id = ?"
                + " AND status IN ('open', 'accepted')",
            Integer.class, tenantId, projectId);
    return count == null ? 0 : count;
  }

  @Override
  public void updateStatus(UUID requestId, Requests.Status status, String by, Instant at) {
    jdbc.update(
        "UPDATE resource_requests SET status = ?, status_by = ?, status_at = ? WHERE id = ?",
        status.wire(), by, at, requestId);
  }

  @Override
  public void insertComment(Requests.Comment c) {
    jdbc.update(
        "INSERT INTO resource_request_comments (id, request_id, author_id, author, body, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?)",
        c.id(), c.requestId(), c.authorId(), c.author(), c.body(), c.createdAt());
  }

  @Override
  public List<Requests.Comment> comments(Collection<UUID> requestIds) {
    if (requestIds.isEmpty()) {
      return List.of();
    }
    String marks = String.join(", ", java.util.Collections.nCopies(requestIds.size(), "?"));
    return jdbc.query(
        "SELECT * FROM resource_request_comments WHERE request_id IN (" + marks + ")"
            + " ORDER BY created_at",
        COMMENT, requestIds.toArray());
  }
}
