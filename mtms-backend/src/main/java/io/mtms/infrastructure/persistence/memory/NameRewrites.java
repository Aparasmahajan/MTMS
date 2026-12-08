package io.mtms.infrastructure.persistence.memory;

import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Modules;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The in-memory half of renaming somebody everywhere: the records this store keeps a name on as
 * text — audit entries, ticks and FNI sign-offs — within the given projects.
 */
final class NameRewrites {

  private NameRewrites() {}

  static void apply(InMemoryDatabase db, Set<UUID> projects, String oldName, String newName) {
    replace(
        db.audit,
        entry -> projects.contains(entry.projectId()) && oldName.equals(entry.who()),
        entry ->
            new Audit.AuditEntry(
                entry.id(), entry.projectId(), entry.subModuleId(), entry.subActivityId(),
                entry.scope(), entry.label(), entry.what(), newName, entry.at()));

    Set<UUID> subModules =
        db.subModules.stream()
            .filter(module -> projects.contains(module.projectId()))
            .map(Modules.SubModule::id)
            .collect(java.util.stream.Collectors.toSet());

    replace(
        db.cells,
        cell -> subModules.contains(cell.subModuleId()) && oldName.equals(cell.changedBy()),
        cell ->
            new Modules.Cell(
                cell.subModuleId(), cell.subActivityId(), cell.columnKey(), cell.status(),
                newName, cell.changedAt()));

    replace(
        db.subModules,
        module -> subModules.contains(module.id()) && oldName.equals(module.fniClosedBy()),
        module ->
            new Modules.SubModule(
                module.id(), module.projectId(), module.moduleName(), module.name(),
                module.libraryEntryId(), module.fniTargetDate(), module.fniClosedAt(), newName,
                module.createdAt()));
  }

  /** Requests and their replies, and who set an allocation, in the given organisations. */
  static void applyToRequests(
      InMemoryDatabase db, Set<UUID> tenants, String oldName, String newName) {
    replace(
        db.requests,
        r -> tenants.contains(r.tenantId())
            && (oldName.equals(r.raisedBy()) || oldName.equals(r.statusBy())),
        r ->
            new io.mtms.domain.model.Requests.Request(
                r.id(), r.tenantId(), r.projectId(), r.kind(), r.subjectUserId(), r.note(),
                r.dueDate(), r.share(), r.status(), r.raisedById(),
                oldName.equals(r.raisedBy()) ? newName : r.raisedBy(), r.raisedAt(),
                oldName.equals(r.statusBy()) ? newName : r.statusBy(), r.statusAt()));
    Set<UUID> ids =
        db.requests.stream()
            .filter(r -> tenants.contains(r.tenantId()))
            .map(io.mtms.domain.model.Requests.Request::id)
            .collect(java.util.stream.Collectors.toSet());
    replace(
        db.requestComments,
        c -> ids.contains(c.requestId()) && oldName.equals(c.author()),
        c ->
            new io.mtms.domain.model.Requests.Comment(
                c.id(), c.requestId(), c.authorId(), newName, c.body(), c.createdAt()));
    replace(
        db.allocations,
        row -> tenants.contains(row.tenantId()) && oldName.equals(row.setBy()),
        row ->
            new io.mtms.domain.model.Allocations.Allocation(
                row.id(), row.tenantId(), row.userId(), row.projectId(), row.percent(),
                row.fromDate(), row.toDate(), row.note(), newName, row.setAt()));
  }

  private static <T> void replace(List<T> rows, Predicate<T> match, Function<T, T> change) {
    for (int i = 0; i < rows.size(); i++) {
      if (match.test(rows.get(i))) {
        rows.set(i, change.apply(rows.get(i)));
      }
    }
  }
}
