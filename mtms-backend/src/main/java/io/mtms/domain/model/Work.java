package io.mtms.domain.model;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What people actually did, day by day, and the days they were never going to work.
 *
 * <p>Assignments say who should be doing what by when. A work log entry says what one person did
 * on one day; leave says which days a person (or, for a holiday, everybody) was away. The
 * schedule is judged against working days with leave taken out, so a long weekend is not three
 * days of silence.
 */
public final class Work {

  private Work() {}

  public static final List<String> DEFAULT_LEAVE_TYPES = List.of("Leave", "Sick", "Holiday", "Comp-off");

  /**
   * One project's rules for the log and for leave. Every project has these: one that never
   * changed a setting runs on {@link #defaults}.
   *
   * @param editWindowDays days after the work date an entry may still be changed or removed by
   *     its author. After that it is a record.
   * @param quietAfterDays working days without an entry before an active assignment is flagged.
   * @param selfLeave whether members may record their own leave.
   */
  public record Settings(
      UUID projectId,
      boolean hoursRequired,
      BigDecimal maxHoursPerDay,
      int editWindowDays,
      int quietAfterDays,
      Set<DayOfWeek> workingDays,
      boolean selfLeave,
      List<String> leaveTypes) {

    public Settings {
      workingDays = workingDays == null || workingDays.isEmpty()
          ? EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)
          : EnumSet.copyOf(workingDays);
      leaveTypes = leaveTypes == null || leaveTypes.isEmpty()
          ? DEFAULT_LEAVE_TYPES
          : List.copyOf(leaveTypes);
      maxHoursPerDay = maxHoursPerDay == null ? new BigDecimal("12.00") : maxHoursPerDay;
    }

    public static Settings defaults(UUID projectId) {
      return new Settings(
          projectId, false, new BigDecimal("12.00"), 7, 3,
          EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), true, DEFAULT_LEAVE_TYPES);
    }

    public boolean isWorkingDay(LocalDate date) {
      return workingDays.contains(date.getDayOfWeek());
    }

    /** The first working day after {@code date}. Holidays are not considered. */
    public LocalDate nextWorkingDay(LocalDate date) {
      LocalDate next = date.plusDays(1);
      // workingDays is never empty, so this ends within a week.
      while (!isWorkingDay(next)) {
        next = next.plusDays(1);
      }
      return next;
    }

    /** "1,2,3,4,5" — how the days are stored. */
    public String workingDaysWire() {
      return String.join(
          ",", workingDays.stream().sorted().map(day -> String.valueOf(day.getValue())).toList());
    }

    public static Set<DayOfWeek> parseWorkingDays(String wire) {
      Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
      if (wire != null) {
        for (String part : wire.split(",")) {
          String trimmed = part.trim();
          if (!trimmed.isEmpty()) {
            days.add(DayOfWeek.of(Integer.parseInt(trimmed)));
          }
        }
      }
      return days;
    }
  }

  /**
   * One person's work on one day.
   *
   * @param subActivityId optional: the piece of the sub-module it was on.
   * @param stepEntryId optional: the checklist step it was towards.
   * @param hours optional unless the project requires it.
   * @param blocker what is in the way, if anything. The thing a lead most needs to read.
   */
  public record Log(
      UUID id,
      UUID projectId,
      UUID userId,
      UUID subModuleId,
      UUID subActivityId,
      UUID stepEntryId,
      LocalDate workDate,
      BigDecimal hours,
      String summary,
      String blocker,
      Instant createdAt,
      Instant updatedAt) {

    public Log edited(
        UUID subActivity, UUID stepEntry, LocalDate date, BigDecimal newHours, String newSummary,
        String newBlocker, Instant at) {
      return edited(subModuleId, subActivity, stepEntry, date, newHours, newSummary, newBlocker, at);
    }

    /** The same, moved to another sub-module: an entry filed on the wrong one can be put right. */
    public Log edited(
        UUID subModule, UUID subActivity, UUID stepEntry, LocalDate date, BigDecimal newHours,
        String newSummary, String newBlocker, Instant at) {
      return new Log(
          id, projectId, userId, subModule, subActivity, stepEntry, date, newHours, newSummary,
          newBlocker, createdAt, at);
    }

    /** Whether its author may still change it on {@code today}. */
    public boolean isEditable(LocalDate today, int editWindowDays) {
      return !workDate.isBefore(today.minusDays(editWindowDays));
    }
  }

  /**
   * Leave for one person, or a holiday for everybody when {@code userId} is null.
   *
   * @param type the leave type's text at the time — not a reference, so renaming a type later
   *     does not rewrite what old entries said.
   * @param halfDay single-day entries only.
   */
  public record Leave(
      UUID id,
      UUID projectId,
      UUID userId,
      LocalDate startDate,
      LocalDate endDate,
      String type,
      boolean halfDay,
      String note,
      String createdBy,
      Instant createdAt) {

    public boolean isHoliday() {
      return userId == null;
    }

    public boolean covers(LocalDate date) {
      return !date.isBefore(startDate) && !date.isAfter(endDate);
    }

    public boolean overlaps(LocalDate from, LocalDate to) {
      return !startDate.isAfter(to) && !endDate.isBefore(from);
    }

    /** Whether this takes {@code userId} out on {@code date} — their own leave or a holiday. */
    public boolean appliesTo(UUID user, LocalDate date) {
      return covers(date) && (isHoliday() || userId.equals(user));
    }
  }
}
