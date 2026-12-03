package io.mtms.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Who owns what.
 *
 * <p>One overall owner, plus one owner per team. A module reads:
 *
 * <pre>
 *   Overall owner    Paras Mahajan
 *   Dev team         Bhavnish, Dhruv
 *   QA team          Vinayak, Muskan
 *   SME              Anand
 *   DevOps           Narayana
 * </pre>
 *
 * <p>Three things follow from that being a table of rows rather than a field, and each of them
 * was asked for separately:
 *
 * <ul>
 *   <li><strong>Several people per row.</strong> Two names under "Dev team" is two rows.
 *   <li><strong>Owners per team.</strong> The team is a {@code roleId} — so the teams a project
 *       has are the roles its admin set up, and a project with no SME simply has no SME role and
 *       therefore no SME row. There is no second list of "teams" to keep in step with the roles.
 *   <li><strong>Different owners at each level.</strong> The scope is (type, id), so a
 *       sub-module's owners are its own and not inherited from the module above it.
 * </ul>
 *
 * <p><strong>An owner is a real account, not a typed-in name.</strong> That is the change from
 * what this replaces, and it is the whole reason notifications and @mentions become possible:
 * nothing can ever be sent to a name. The old {@code sub_modules.owner} column still holds the
 * names people typed and is still shown on the matrix; it is superseded by this and is not
 * written by it, because converting one to the other is a change to existing data rather than a
 * new field.
 */
public final class Owners {

  private Owners() {}

  /**
   * Where one person's piece of work stands.
   *
   * <p>Three states, set by the assignee or by whoever manages assignments. Lateness is not a
   * state: it is a due date in the past on work that is not done, worked out when it is read, so
   * it can never be out of date.
   */
  public enum Status {
    NOT_STARTED("not_started"),
    ACTIVE("active"),
    DONE("done");

    private final String wire;

    Status(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    public static Status fromWire(String wire) {
      String value = wire == null ? "" : wire.trim().toLowerCase(java.util.Locale.ROOT);
      for (Status status : values()) {
        if (status.wire.equals(value)) {
          return status;
        }
      }
      throw new IllegalArgumentException("Unknown assignment status: " + wire);
    }
  }

  /**
   * One person assigned to one thing, in one capacity, with dates.
   *
   * @param roleId the team they work on it for. {@code null} is the <em>overall</em> owner — the
   *     one name to ask when you do not know which team's problem it is. Null rather than a magic
   *     role, because "overall" is not a team and inventing a role for it would put it in every
   *     picker that lists teams.
   * @param userId a real account. An owner who cannot sign in is a name in a box.
   * @param plannedStart when the work is meant to start. Optional.
   * @param dueDate when it is meant to be finished. Optional, and never before the planned start.
   * @param startedAt set the first time the status becomes active; kept if it goes back.
   * @param finishedAt set when the status becomes done; cleared if it is reopened.
   * @param cascadeDown only on a module: this assignment also applies to every sub-module on the
   *     module, including ones created later. The copies are rows of their own.
   */
  public record Owner(
      UUID id,
      UUID projectId,
      Scope scopeType,
      UUID scopeId,
      UUID roleId,
      UUID userId,
      Instant createdAt,
      LocalDate plannedStart,
      LocalDate dueDate,
      Status status,
      Instant startedAt,
      Instant finishedAt,
      boolean cascadeDown) {

    public Owner {
      status = status == null ? Status.NOT_STARTED : status;
    }

    /** An assignment with no dates yet — what everything before dates constructed. */
    public Owner(
        UUID id,
        UUID projectId,
        Scope scopeType,
        UUID scopeId,
        UUID roleId,
        UUID userId,
        Instant createdAt) {
      this(id, projectId, scopeType, scopeId, roleId, userId, createdAt,
          null, null, Status.NOT_STARTED, null, null, false);
    }

    /** True for the overall owner, as opposed to a team's. */
    public boolean isOverall() {
      return roleId == null;
    }

    /** Past its due date and not done. {@code today} is a parameter: this package has no clock. */
    public boolean isOverdue(LocalDate today) {
      return dueDate != null && status != Status.DONE && dueDate.isBefore(today);
    }

    public Owner withDates(LocalDate nextStart, LocalDate nextDue) {
      return new Owner(id, projectId, scopeType, scopeId, roleId, userId, createdAt,
          nextStart, nextDue, status, startedAt, finishedAt, cascadeDown);
    }

    public Owner withCascade(boolean next) {
      return new Owner(id, projectId, scopeType, scopeId, roleId, userId, createdAt,
          plannedStart, dueDate, status, startedAt, finishedAt, next);
    }

    /**
     * Moves to a new status, stamping when work started and finished.
     *
     * <p>{@code startedAt} is the first time it went active and survives going back; {@code
     * finishedAt} belongs to the current "done" only, so reopening clears it.
     */
    public Owner withStatus(Status next, Instant at) {
      Instant started = startedAt;
      if (started == null && (next == Status.ACTIVE || next == Status.DONE)) {
        started = at;
      }
      Instant finished = next == Status.DONE ? (status == Status.DONE ? finishedAt : at) : null;
      return new Owner(id, projectId, scopeType, scopeId, roleId, userId, createdAt,
          plannedStart, dueDate, next, started, finished, cascadeDown);
    }

    /** A copy of this assignment on another thing: same person, team and dates, fresh state. */
    public Owner copyTo(Scope targetType, UUID targetId, Instant at) {
      return new Owner(UUID.randomUUID(), projectId, targetType, targetId, roleId, userId, at,
          plannedStart, dueDate, Status.NOT_STARTED, null, null, false);
    }
  }
}
