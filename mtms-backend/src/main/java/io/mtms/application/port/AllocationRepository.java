package io.mtms.application.port;

import io.mtms.domain.model.Allocations;
import java.util.List;
import java.util.UUID;

/** Allocation rows. Every read is scoped to one organisation. */
public interface AllocationRepository {

  /** Every row in the organisation, oldest start first. */
  List<Allocations.Allocation> byTenant(UUID tenantId);

  /** One person's rows, on every project. */
  List<Allocations.Allocation> byUser(UUID tenantId, UUID userId);

  /** Replaces everything one person has on one project with {@code rows}, in one go. */
  void replace(UUID tenantId, UUID userId, UUID projectId, List<Allocations.Allocation> rows);
}
