package io.mtms.infrastructure.persistence.jdbc;

import io.mtms.application.port.AllocationRepository;
import io.mtms.domain.model.Allocations;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Allocation rows, on MySQL. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "mysql")
public class JdbcAllocationRepository implements AllocationRepository {

  private static final RowMapper<Allocations.Allocation> ROW =
      (rs, n) ->
          new Allocations.Allocation(
              Sql.uuid(rs, "id"),
              Sql.uuid(rs, "tenant_id"),
              Sql.uuid(rs, "user_id"),
              Sql.uuid(rs, "project_id"),
              rs.getInt("percent"),
              Sql.date(rs, "from_date"),
              Sql.date(rs, "to_date"),
              rs.getString("note"),
              rs.getString("set_by"),
              Sql.instant(rs, "set_at"));

  private final Db jdbc;

  public JdbcAllocationRepository(JdbcTemplate jdbc) {
    this.jdbc = new Db(jdbc);
  }

  @Override
  public List<Allocations.Allocation> byTenant(UUID tenantId) {
    return jdbc.query(
        "SELECT * FROM allocations WHERE tenant_id = ? ORDER BY from_date, id", ROW, tenantId);
  }

  @Override
  public List<Allocations.Allocation> byUser(UUID tenantId, UUID userId) {
    return jdbc.query(
        "SELECT * FROM allocations WHERE tenant_id = ? AND user_id = ? ORDER BY from_date, id",
        ROW, tenantId, userId);
  }

  @Override
  public void replace(
      UUID tenantId, UUID userId, UUID projectId, List<Allocations.Allocation> rows) {
    jdbc.update(
        "DELETE FROM allocations WHERE tenant_id = ? AND user_id = ? AND project_id = ?",
        tenantId, userId, projectId);
    for (Allocations.Allocation row : rows) {
      jdbc.update(
          """
          INSERT INTO allocations (id, tenant_id, user_id, project_id, percent, from_date, to_date,
                                   note, set_by, set_at)
          VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          """,
          row.id(), row.tenantId(), row.userId(), row.projectId(), row.percent(),
          Sql.date(row.fromDate()), Sql.date(row.toDate()), row.note(), row.setBy(), row.setAt());
    }
  }
}
