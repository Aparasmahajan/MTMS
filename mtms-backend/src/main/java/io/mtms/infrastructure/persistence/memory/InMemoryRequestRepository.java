package io.mtms.infrastructure.persistence.memory;

import io.mtms.application.port.RequestRepository;
import io.mtms.domain.model.Requests;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/** Requests and their replies, over {@link InMemoryDatabase}. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "memory", matchIfMissing = true)
public class InMemoryRequestRepository implements RequestRepository {

  private final InMemoryDatabase db;

  public InMemoryRequestRepository(InMemoryDatabase db) {
    this.db = db;
  }

  @Override
  public void insert(Requests.Request request) {
    db.requests.add(request);
  }

  @Override
  public Optional<Requests.Request> find(UUID tenantId, UUID requestId) {
    return db.requests.stream()
        .filter(r -> r.id().equals(requestId) && r.tenantId().equals(tenantId))
        .findFirst();
  }

  @Override
  public List<Requests.Request> byTenant(UUID tenantId) {
    return db.requests.stream()
        .filter(r -> r.tenantId().equals(tenantId))
        .sorted(Comparator.comparing(Requests.Request::raisedAt).reversed())
        .toList();
  }

  @Override
  public List<Requests.Request> byProject(UUID tenantId, UUID projectId) {
    return byTenant(tenantId).stream()
        .filter(
            r ->
                r.projectId().equals(projectId)
                    || (r.share() != null && r.share().forProjectId().equals(projectId)))
        .toList();
  }

  @Override
  public int openOn(UUID tenantId, UUID projectId) {
    return (int)
        byTenant(tenantId).stream()
            .filter(r -> r.projectId().equals(projectId) && r.status().isOpen())
            .count();
  }

  @Override
  public synchronized void updateStatus(
      UUID requestId, Requests.Status status, String by, Instant at) {
    for (int i = 0; i < db.requests.size(); i++) {
      Requests.Request r = db.requests.get(i);
      if (r.id().equals(requestId)) {
        db.requests.set(i, r.moved(status, by, at));
      }
    }
  }

  @Override
  public void insertComment(Requests.Comment comment) {
    db.requestComments.add(comment);
  }

  @Override
  public List<Requests.Comment> comments(Collection<UUID> requestIds) {
    return db.requestComments.stream()
        .filter(c -> requestIds.contains(c.requestId()))
        .sorted(Comparator.comparing(Requests.Comment::createdAt))
        .toList();
  }
}
