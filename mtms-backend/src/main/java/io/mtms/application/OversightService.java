package io.mtms.application;

import io.mtms.application.port.AccessData;
import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.ProjectData;
import io.mtms.application.port.ProjectRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Work;
import io.mtms.domain.view.OversightView;
import io.mtms.domain.view.Snapshot;
import io.mtms.domain.view.Views;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Organisation screens: every project and every person in one organisation.
 *
 * <p>For somebody holding {@code org.monitor} organisation-wide (an Org admin or an Admin) and for
 * the super admin. Each project is read through {@link SnapshotService} as the reader would see
 * it, so a figure here is the same figure that project's own screens show.
 */
@Service
public class OversightService {

  /**
   * How far ahead leave is sent: the Workload tab's longest window, twelve weeks from this
   * week's Monday. The People and Person tabs show only the next two weeks of it.
   */
  private static final int LEAVE_AHEAD_DAYS = 7 * 13;

  private static final int RECENT_LOGS = 15;

  private final ProjectRepository projects;
  private final AccessRepository access;
  private final ActorFactory actors;
  private final SnapshotService snapshots;

  public OversightService(
      ProjectRepository projects,
      AccessRepository access,
      ActorFactory actors,
      SnapshotService snapshots) {
    this.projects = projects;
    this.access = access;
    this.actors = actors;
    this.snapshots = snapshots;
  }

  /** Refuses anybody without {@code org.monitor} across the whole organisation. */
  public void requireOversight(Actor actor) {
    if (actor.isSuperAdmin()) {
      return;
    }
    UUID tenantId = actor.tenantId();
    boolean oversees =
        access.membershipsOf(actor.userId()).stream()
            .filter(membership -> membership.tenantId().equals(tenantId))
            .filter(membership -> membership.projectId() == null)
            .map(membership -> access.role(tenantId, membership.roleId()))
            .flatMap(java.util.Optional::stream)
            .anyMatch(role -> role.permissions().contains(PermissionKey.ORG_MONITOR));
    if (!oversees) {
      throw ServiceException.forbidden(PermissionKey.ORG_MONITOR.organisationDeniedReason());
    }
  }

  @Transactional(readOnly = true)
  public OversightView of(Actor actor, LocalDate today) {
    requireOversight(actor);

    UUID tenantId = actor.tenantId();
    LocalDate weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    LocalDate weekEnd = weekStart.plusDays(6);
    LocalDate lastWeekStart = weekStart.minusDays(7);
    LocalDate leaveUntil = today.plusDays(LEAVE_AHEAD_DAYS);

    AccessData accessData = access.load(tenantId);
    Map<UUID, Tenancy.Role> roleById = new HashMap<>();
    accessData.roles().forEach(role -> roleById.put(role.id(), role));
    List<Tenancy.User> people =
        accessData.users().stream()
            .filter(user -> user.status() != Tenancy.UserStatus.DEACTIVATED)
            .toList();

    Map<UUID, PersonTotals> totals = new LinkedHashMap<>();
    people.forEach(user -> totals.put(user.id(), new PersonTotals()));

    List<OversightView.ProjectRow> projectRows = new ArrayList<>();
    String tenantName = "";

    for (Projects.Project project : projects.findAllByTenant(tenantId)) {
      ProjectData data = projects.load(tenantId, project.id()).orElse(null);
      if (data == null) {
        continue;
      }
      tenantName = data.tenant().name();
      Snapshot snapshot = snapshots.of(actors.build(actor.userId(), tenantId, project.id()));
      List<Views.SubModuleView> subModules = snapshot.subModules();

      Map<String, String> labelOf = new HashMap<>();
      for (Views.SubModuleView view : subModules) {
        labelOf.put(view.id(), view.moduleName() + " · " + view.name());
        for (Views.SubActivityView sub : view.subActivities()) {
          labelOf.put(sub.id(), view.moduleName() + " · " + view.name() + " → " + sub.name());
        }
      }

      // --- the project's own figures
      int overdueAssignments = 0;
      for (Tenancy.User user : people) {
        List<Views.AssignmentView> assignments =
            SnapshotProjection.myWork(data, accessData, subModules, user.id());
        PersonTotals person = totals.get(user.id());
        for (Views.AssignmentView assignment : assignments) {
          boolean open = !"done".equals(assignment.status());
          LocalDate due = assignment.dueDate() == null ? null : LocalDate.parse(assignment.dueDate());
          if (open && due != null && due.isBefore(today)) {
            overdueAssignments++;
            person.overdue++;
          }
          if (open) {
            person.active++;
            if (due != null && !due.isBefore(today) && !due.isAfter(weekEnd)) {
              person.dueThisWeek++;
            }
          }
          person.assignments.add(
              new OversightView.AssignmentRow(
                  project.id().toString(),
                  project.key(),
                  assignment.ownerId(),
                  assignment.subModuleId(),
                  assignment.label(),
                  assignment.team(),
                  assignment.plannedStart(),
                  assignment.dueDate(),
                  assignment.status(),
                  assignment.readiness(),
                  assignment.closed()));
        }
      }

      for (Work.Log log : data.work().logs()) {
        PersonTotals person = totals.get(log.userId());
        if (person == null) {
          continue;
        }
        BigDecimal hours = log.hours() == null ? BigDecimal.ZERO : log.hours();
        if (!log.workDate().isBefore(weekStart) && !log.workDate().isAfter(weekEnd)) {
          person.hoursThisWeek = person.hoursThisWeek.add(hours);
        } else if (!log.workDate().isBefore(lastWeekStart) && log.workDate().isBefore(weekStart)) {
          person.hoursLastWeek = person.hoursLastWeek.add(hours);
        }
        String on =
            log.subActivityId() != null
                ? labelOf.get(log.subActivityId().toString())
                : log.subModuleId() == null ? null : labelOf.get(log.subModuleId().toString());
        person.logs.add(
            new Dated<>(
                log.workDate(),
                log.createdAt(),
                new OversightView.LogRow(
                    project.key(),
                    on == null ? "—" : on,
                    log.workDate().toString(),
                    log.hours(),
                    log.summary(),
                    log.blocker())));
      }

      for (Work.Leave leave : data.work().leave()) {
        PersonTotals person = leave.userId() == null ? null : totals.get(leave.userId());
        if (person == null || leave.endDate().isBefore(today) || leave.startDate().isAfter(leaveUntil)) {
          continue;
        }
        if (!leave.startDate().isAfter(today)) {
          person.onLeaveToday = true;
        }
        person.leave.add(
            new OversightView.LeaveRow(
                project.key(),
                leave.startDate().toString(),
                leave.endDate().toString(),
                leave.type(),
                leave.halfDay()));
      }

      int fullyDone = (int) subModules.stream().filter(view -> view.readiness() == 100).count();
      int notStarted = (int) subModules.stream().filter(view -> view.readiness() == 0).count();
      int readiness =
          (int) Math.round(
              subModules.stream().mapToInt(Views.SubModuleView::readiness).average().orElse(0));
      int late =
          (int)
              subModules.stream()
                  .filter(view -> !view.closed())
                  .filter(
                      view ->
                          view.process().stream()
                                  .anyMatch(step -> step.daysLate() > 0 && !finished(step))
                              || (view.fniTargetDate() != null
                                  && LocalDate.parse(view.fniTargetDate()).isBefore(today)))
                  .count();

      List<OversightView.StageCount> stages = stageCounts(snapshot, subModules);

      List<Views.ThreadView> openTickets =
          snapshot.tickets().stream()
              .filter(ticket -> !"closed".equals(ticket.stageCategory()))
              .toList();
      int overdueTickets =
          (int)
              openTickets.stream()
                  .filter(ticket -> ticket.dueDate() != null)
                  .filter(ticket -> LocalDate.parse(ticket.dueDate()).isBefore(today))
                  .count();

      Set<String> active =
          people.stream()
              .filter(user -> user.status() == Tenancy.UserStatus.ACTIVE)
              .map(user -> user.id().toString())
              .collect(Collectors.toSet());
      int onProject =
          (int)
              snapshot.members().stream()
                  .map(Views.MemberView::userId)
                  .filter(active::contains)
                  .distinct()
                  .count();

      Instant lastActivity =
          data.audit().stream().map(Audit.AuditEntry::at).max(Comparator.naturalOrder()).orElse(null);

      projectRows.add(
          new OversightView.ProjectRow(
              project.id().toString(),
              project.key(),
              project.name(),
              project.configured(),
              project.archived(),
              snapshot.project().subModuleLabel(),
              subModules.size(),
              fullyDone,
              notStarted,
              readiness,
              stages,
              late,
              openTickets.size(),
              overdueTickets,
              overdueAssignments,
              onProject,
              lastActivity == null ? null : lastActivity.toString()));
    }

    if (tenantName.isEmpty()) {
      tenantName = access.findTenant(tenantId).map(Tenancy.Tenant::name).orElse("");
    }

    List<OversightView.PersonRow> personRows = new ArrayList<>();
    for (Tenancy.User user : people) {
      PersonTotals person = totals.get(user.id());
      String orgWideRole = null;
      List<OversightView.ProjectRole> roles = new ArrayList<>();
      for (Tenancy.Membership membership : accessData.memberships()) {
        if (!membership.userId().equals(user.id())) {
          continue;
        }
        String role =
            roleById.containsKey(membership.roleId()) ? roleById.get(membership.roleId()).name() : "—";
        if (membership.projectId() == null) {
          orgWideRole = role;
        } else {
          String key =
              projectRows.stream()
                  .filter(row -> row.id().equals(membership.projectId().toString()))
                  .map(OversightView.ProjectRow::key)
                  .findFirst()
                  .orElse(null);
          if (key != null) {
            roles.add(new OversightView.ProjectRole(membership.projectId().toString(), key, role));
          }
        }
      }
      roles.sort(Comparator.comparing(OversightView.ProjectRole::projectKey));

      person.assignments.sort(
          Comparator.comparing((OversightView.AssignmentRow row) -> "done".equals(row.status()))
              .thenComparing(
                  OversightView.AssignmentRow::dueDate,
                  Comparator.nullsLast(Comparator.naturalOrder())));
      person.leave.sort(Comparator.comparing(OversightView.LeaveRow::startDate));
      List<OversightView.LogRow> logs =
          person.logs.stream()
              .sorted(
                  Comparator.comparing((Dated<OversightView.LogRow> dated) -> dated.date())
                      .thenComparing(Dated::at, Comparator.nullsFirst(Comparator.naturalOrder()))
                      .reversed())
              .limit(RECENT_LOGS)
              .map(Dated::row)
              .toList();

      personRows.add(
          new OversightView.PersonRow(
              user.id().toString(),
              user.displayName(),
              user.email(),
              user.status().name().toLowerCase(java.util.Locale.ROOT),
              orgWideRole,
              roles,
              person.active,
              person.dueThisWeek,
              person.overdue,
              person.hoursThisWeek,
              person.hoursLastWeek,
              person.onLeaveToday,
              person.leave,
              person.assignments,
              logs));
    }
    personRows.sort(
        Comparator.comparing(OversightView.PersonRow::displayName, String.CASE_INSENSITIVE_ORDER));

    return new OversightView(
        tenantId.toString(),
        tenantName,
        today.toString(),
        weekStart.toString(),
        projectRows,
        personRows);
  }

  // ---------------------------------------------------------------------------

  private static boolean finished(Views.ProcessStepView step) {
    return "done".equals(step.status()) || "skipped".equals(step.status());
  }

  /**
   * Where each sub-module stands in the process: the same rule as the Pipeline screen's
   * {@code pipelinePosition} — the first unfinished stage after the furthest one with activity.
   */
  static int position(List<Views.ProcessStepView> steps) {
    int furthest = -1;
    for (int i = 0; i < steps.size(); i++) {
      String status = steps.get(i).status();
      if ("in_progress".equals(status) || "done".equals(status)) {
        furthest = i;
      }
    }
    int index = Math.max(furthest, 0);
    if (furthest >= 0 && finished(steps.get(furthest))) {
      index = furthest + 1;
    }
    while (index < steps.size() && finished(steps.get(index))) {
      index++;
    }
    return index;
  }

  private static List<OversightView.StageCount> stageCounts(
      Snapshot snapshot, List<Views.SubModuleView> subModules) {
    List<Views.ProcessStageView> stages =
        snapshot.config().processStages() == null
            ? List.of()
            : snapshot.config().processStages().stream().filter(stage -> !stage.archived()).toList();
    if (stages.isEmpty()) {
      return List.of();
    }
    int[] counts = new int[stages.size() + 1];
    for (Views.SubModuleView view : subModules) {
      int index = Math.min(position(view.process()), stages.size());
      counts[index]++;
    }
    List<OversightView.StageCount> out = new ArrayList<>();
    for (int i = 0; i < stages.size(); i++) {
      out.add(new OversightView.StageCount(stages.get(i).name(), counts[i]));
    }
    out.add(new OversightView.StageCount("Done", counts[stages.size()]));
    return out;
  }

  private record Dated<T>(LocalDate date, Instant at, T row) {}

  private static final class PersonTotals {
    int active;
    int dueThisWeek;
    int overdue;
    BigDecimal hoursThisWeek = BigDecimal.ZERO;
    BigDecimal hoursLastWeek = BigDecimal.ZERO;
    boolean onLeaveToday;
    final List<OversightView.LeaveRow> leave = new ArrayList<>();
    final List<OversightView.AssignmentRow> assignments = new ArrayList<>();
    final List<Dated<OversightView.LogRow>> logs = new ArrayList<>();
  }
}
