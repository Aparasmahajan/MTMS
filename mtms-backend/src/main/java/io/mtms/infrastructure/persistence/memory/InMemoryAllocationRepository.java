package io.mtms.infrastructure.persistence.memory;

import io.mtms.application.port.AllocationRepository;
import io.mtms.domain.model.Allocations;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/** Allocation rows, over {@link InMemoryDatabase}. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "memory", matchIfMissing = true)
public class InMemoryAllocationRepository implements AllocationRepository {

  private final InMemoryDatabase db;

  public InMemoryAllocationRepository(InMemoryDatabase db) {
    this.db = db;
  }

  @Override
  public List<Allocations.Allocation> byTenant(UUID tenantId) {
    return db.allocations.stream()
        .filter(row -> row.tenantId().equals(tenantId))
        .sorted(Comparator.comparing(Allocations.Allocation::fromDate))
        .toList();
  }

  @Override
  public List<Allocations.Allocation> byUser(UUID tenantId, UUID userId) {
    return byTenant(tenantId).stream().filter(row -> row.userId().equals(userId)).toList();
  }

  @Override
  public synchronized void replace(
      UUID tenantId, UUID userId, UUID projectId, List<Allocations.Allocation> rows) {
    db.allocations.removeIf(
        row ->
            row.tenantId().equals(tenantId)
                && row.userId().equals(userId)
                && row.projectId().equals(projectId));
    db.allocations.addAll(rows);
  }
}
