package io.mtms.application.port;

import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Scope;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Who owns what, per project.
 *
 * <p>Read whole and joined in memory, like the rest of a project's read: a few dozen rows, and
 * asking per module would be a query behind every row of the matrix.
 *
 * <p>Who and for which team never change on a row: reassigning is a delete and an insert. The
 * dates, the status and the cascade flag do, through {@link #update}.
 */
public interface OwnerRepository {

  /** Every owner row in one project. */
  List<Owners.Owner> load(UUID projectId);

  Optional<Owners.Owner> find(UUID projectId, UUID ownerId);

  /**
   * Adds an owner.
   *
   * <p>Idempotent on (scope, role, user): the schema's unique index folds a null role to a
   * sentinel so that "no particular team" counts as a value, and assigning the same person to
   * the same team on the same thing twice is a no-op rather than a duplicate row on screen.
   */
  void insert(Owners.Owner owner);

  /** Saves the dates, status, start/finish stamps and cascade flag. Nothing else may change. */
  void update(Owners.Owner owner);

  void delete(UUID ownerId);

  /** Which due-date reminder: the day before (or the day of), or once it has passed. */
  enum Reminder {
    DUE,
    OVERDUE
  }

  /**
   * Claims the right to send one reminder for this row's current due date.
   *
   * <p>True exactly once per (row, kind, due date): the claim is a conditional write, so two
   * servers running the daily job at the same moment cannot both send it, and moving the due
   * date arms it again.
   */
  boolean claimReminder(UUID ownerId, Reminder kind, java.time.LocalDate dueDate);

  /** Every owner row on one thing. Used when the thing itself is being removed. */
  List<Owners.Owner> findByScope(UUID projectId, Scope scopeType, UUID scopeId);
}
