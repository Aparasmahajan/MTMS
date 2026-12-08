package io.mtms.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * How much of a person's working time a project holds: 20%, 30%. Set by hand by an admin; it is
 * what was agreed, not a count of the work assigned. Whatever the projects together do not hold
 * is free, for another project to use or ask for.
 */
public final class Allocations {

  private Allocations() {}

  /** Shares are whole steps of this many percent. */
  public static final int STEP = 5;

  /**
   * One person's share of one project over a run of days.
   *
   * @param toDate the last day, or {@code null} for open-ended.
   */
  public record Allocation(
      UUID id,
      UUID tenantId,
      UUID userId,
      UUID projectId,
      int percent,
      LocalDate fromDate,
      LocalDate toDate,
      String note,
      String setBy,
      Instant setAt) {

    /** Whether this row holds time on {@code day}. */
    public boolean covers(LocalDate day) {
      return !day.isBefore(fromDate) && (toDate == null || !day.isAfter(toDate));
    }

    /** Whether any of this row lies on or after {@code day}. */
    public boolean reaches(LocalDate day) {
      return toDate == null || !toDate.isBefore(day);
    }
  }
}
