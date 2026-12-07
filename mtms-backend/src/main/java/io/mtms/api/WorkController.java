package io.mtms.api;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.SnapshotService;
import io.mtms.application.usecase.WorkUseCases;
import io.mtms.domain.view.Snapshot;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The work log, leave and holidays, and their settings.
 *
 * <p>Every route answers with the whole snapshot, like every other write. Reading is not here:
 * the log, leave and settings arrive in the snapshot's {@code work}.
 */
@RestController
public class WorkController {

  private final WorkUseCases work;
  private final SnapshotService snapshots;

  public WorkController(WorkUseCases work, SnapshotService snapshots) {
    this.work = work;
    this.snapshots = snapshots;
  }

  /**
   * @param workDate {@code yyyy-mm-dd}; today if absent.
   * @param hours optional unless the project requires it.
   */
  public record LogRequest(
      UUID subModuleId,
      UUID subActivityId,
      UUID stepEntryId,
      String workDate,
      BigDecimal hours,
      String summary,
      String blocker) {}

  public record LeaveRequest(
      UUID userId,
      Boolean holiday,
      String startDate,
      String endDate,
      String leaveType,
      Boolean halfDay,
      String note) {}

  /** @param workingDays ISO day numbers, Monday = 1. */
  public record SettingsRequest(
      Boolean hoursRequired,
      BigDecimal maxHoursPerDay,
      Integer editWindowDays,
      Integer quietAfterDays,
      List<Integer> workingDays,
      Boolean selfLeave,
      List<String> leaveTypes) {}

  @PostMapping("/api/v1/work-logs")
  public ApiResponse.Success<Snapshot> log(@RequestBody LogRequest request, Actor actor) {
    work.log(actor, entry(request, LocalDate.now()));
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PatchMapping("/api/v1/work-logs/{id}")
  public ApiResponse.Success<Snapshot> updateLog(
      @PathVariable("id") UUID logId, @RequestBody LogRequest request, Actor actor) {
    work.updateLog(actor, logId, entry(request, null));
    return ApiResponse.ok(snapshots.of(actor));
  }

  @DeleteMapping("/api/v1/work-logs/{id}")
  public ApiResponse.Success<Snapshot> deleteLog(@PathVariable("id") UUID logId, Actor actor) {
    work.deleteLog(actor, logId);
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PostMapping("/api/v1/leave")
  public ApiResponse.Success<Snapshot> recordLeave(@RequestBody LeaveRequest request, Actor actor) {
    work.recordLeave(
        actor,
        new WorkUseCases.LeaveRequest(
            request.userId(),
            Boolean.TRUE.equals(request.holiday()),
            date(request.startDate(), "start_date"),
            date(request.endDate(), "end_date"),
            request.leaveType(),
            Boolean.TRUE.equals(request.halfDay()),
            request.note()));
    return ApiResponse.ok(snapshots.of(actor));
  }

  @DeleteMapping("/api/v1/leave/{id}")
  public ApiResponse.Success<Snapshot> removeLeave(@PathVariable("id") UUID leaveId, Actor actor) {
    work.removeLeave(actor, leaveId);
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PatchMapping("/api/v1/work-settings")
  public ApiResponse.Success<Snapshot> updateSettings(
      @RequestBody SettingsRequest request, Actor actor) {
    if (request.maxHoursPerDay() == null
        || request.editWindowDays() == null
        || request.quietAfterDays() == null
        || request.workingDays() == null
        || request.leaveTypes() == null) {
      throw ServiceException.validation(
          "Send every setting: max_hours_per_day, edit_window_days, quiet_after_days,"
              + " working_days and leave_types.");
    }
    Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
    for (Integer day : request.workingDays()) {
      if (day == null || day < 1 || day > 7) {
        throw ServiceException.validation("Working days are numbered 1 (Monday) to 7 (Sunday).");
      }
      days.add(DayOfWeek.of(day));
    }
    work.updateSettings(
        actor,
        new WorkUseCases.SettingsRequest(
            Boolean.TRUE.equals(request.hoursRequired()),
            request.maxHoursPerDay(),
            request.editWindowDays(),
            request.quietAfterDays(),
            days,
            !Boolean.FALSE.equals(request.selfLeave()),
            request.leaveTypes()));
    return ApiResponse.ok(snapshots.of(actor));
  }

  private static WorkUseCases.LogEntry entry(LogRequest request, LocalDate defaultDate) {
    LocalDate date = date(request.workDate(), "work_date");
    return new WorkUseCases.LogEntry(
        request.subModuleId(),
        request.subActivityId(),
        request.stepEntryId(),
        date == null ? defaultDate : date,
        request.hours(),
        request.summary(),
        request.blocker());
  }

  private static LocalDate date(String value, String field) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return LocalDate.parse(value.trim());
    } catch (DateTimeParseException e) {
      throw ServiceException.validation(field + " must be a date written yyyy-mm-dd.");
    }
  }
}
