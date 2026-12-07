package io.mtms.domain.view;

import java.math.BigDecimal;
import java.util.List;

/**
 * The organisation at a glance, for an Org admin or the super admin: every project and every
 * person, with facts only. Nothing here judges ("overloaded", "at risk"); the reader does.
 *
 * <p>Every figure is counted over the same projection the project screens render, so the numbers
 * here and on a project's Overview, Schedule or Pipeline cannot disagree.
 *
 * @param today the date the figures were counted for, as the reader's screen gave it.
 * @param weekStart Monday of that week, which "this week" and the hours are measured from.
 */
public record OversightView(
    String orgId,
    String orgName,
    String today,
    String weekStart,
    List<ProjectRow> projects,
    List<PersonRow> people) {

  /**
   * One project.
   *
   * @param readiness the average readiness of its sub-modules, 0 when it has none.
   * @param stages sub-modules per process stage they have reached, in stage order, with "Done"
   *     last; empty when the project has no process stages.
   * @param late sub-modules with a process stage open past its plan, or past their target date.
   * @param overdueAssignments assignments not done and past their due date.
   * @param people active people who can open the project, organisation-wide grants included.
   * @param lastActivity the newest change in its history, or null.
   */
  public record ProjectRow(
      String id,
      String key,
      String name,
      boolean configured,
      boolean archived,
      String subModuleLabel,
      int subModules,
      int fullyDone,
      int notStarted,
      int readiness,
      List<StageCount> stages,
      int late,
      int openTickets,
      int overdueTickets,
      int overdueAssignments,
      int people,
      String lastActivity) {}

  public record StageCount(String label, int count) {}

  /**
   * One person, found by email.
   *
   * @param orgWideRole the role they hold on every project, or null.
   * @param projects the projects they hold a role on by name. An organisation-wide role covers
   *     the rest and is given separately.
   * @param onLeaveToday whether a leave entry of theirs covers today.
   * @param leave their leave from today to two weeks out.
   * @param recentLogs their newest work log entries across every project.
   */
  public record PersonRow(
      String userId,
      String displayName,
      String email,
      String status,
      String orgWideRole,
      List<ProjectRole> projects,
      int active,
      int dueThisWeek,
      int overdue,
      BigDecimal hoursThisWeek,
      BigDecimal hoursLastWeek,
      boolean onLeaveToday,
      List<LeaveRow> leave,
      List<AssignmentRow> assignments,
      List<LogRow> recentLogs) {}

  public record ProjectRole(String projectId, String projectKey, String role) {}

  public record LeaveRow(
      String projectKey, String startDate, String endDate, String type, boolean halfDay) {}

  /** One assignment, with the project it is in. Same fields as My work. */
  public record AssignmentRow(
      String projectId,
      String projectKey,
      String ownerId,
      String subModuleId,
      String label,
      String team,
      String plannedStart,
      String dueDate,
      String status,
      int readiness,
      boolean closed) {}

  public record LogRow(
      String projectKey,
      String label,
      String workDate,
      BigDecimal hours,
      String summary,
      String blocker) {}
}
