package io.mtms.application.port;

import io.mtms.domain.model.Requests;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Requests and their replies. Every read is scoped to one organisation. */
public interface RequestRepository {

  void insert(Requests.Request request);

  Optional<Requests.Request> find(UUID tenantId, UUID requestId);

  /** Newest first. */
  List<Requests.Request> byTenant(UUID tenantId);

  /** Newest first: those sent to the project, and the share requests it sent. */
  List<Requests.Request> byProject(UUID tenantId, UUID projectId);

  /** Open or accepted, on one project. */
  int openOn(UUID tenantId, UUID projectId);

  void updateStatus(UUID requestId, Requests.Status status, String by, Instant at);

  void insertComment(Requests.Comment comment);

  /** Oldest first, for the given requests. */
  List<Requests.Comment> comments(Collection<UUID> requestIds);
}
