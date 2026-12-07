package io.mtms.application;

import io.mtms.application.port.AccessData;
import io.mtms.application.port.ProjectData;
import io.mtms.application.port.TicketData;
import io.mtms.domain.DriftAnalysis;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.PromotionGate;
import io.mtms.domain.StepGate;
import io.mtms.domain.Timing;
import io.mtms.domain.StatusVocabulary;
import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Drift;
import io.mtms.domain.model.Discussions;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Steps;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Tickets;
import io.mtms.domain.model.Work;
import io.mtms.domain.view.DriftViews;
import io.mtms.domain.view.Snapshot;
import io.mtms.domain.view.StepViews;
import io.mtms.domain.view.Views;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Assembles everything the ten screens read, in one pass.
 *
 * <p>A port of {@code buildSnapshot} in {@code lib/server/service.ts}. A whole project is a few
 * hundred cells, so one projection is both simpler and faster than ten per-screen queries, and
 * it is the reason a mutation can return the new state of the world rather than a bare 204 and
 * three follow-up requests.
 *
 * <p>Stateless and side-effect free: it is given data and returns a view of it. Everything that
 * needs a clock or a database happened before it was called. That is what lets the whole
 * projection be tested against literals, and what makes caching it safe.
 */
public final class SnapshotProjection {

  private final String ticketBaseUrl;

  public SnapshotProjection(String ticketBaseUrl) {
    this.ticketBaseUrl = ticketBaseUrl;
  }

  private static final DateTimeFormatter SHORT_DATE =
      DateTimeFormatter.ofPattern("d MMM", Locale.UK).withZone(ZoneOffset.UTC);

  private static final List<String> DEFECT_PHASES =
      List.of("Staging test", "Preprod test", "Prod deployment");

  public Snapshot build(
      Actor actor,
      ProjectData data,
      AccessData access,
      List<Projects.Project> allProjects,
      Map<UUID, Integer> subModuleCounts,
      List<Notifications.Notification> inbox,
      Instant now) {

    // Reading a project you cannot see is a 403, and it is checked here rather than in the
    // controller so that every path into the projection is covered by the same line.
    actor.require(PermissionKey.PROJECT_VIEW);

    // Every column is projected onto every sub-module, including those behind a switched-off
    // environment: the cells stay addressable and come back untouched when it is switched on
    // again. `activeColumns` is what decides the grid and the maths.
    List<Projects.DeliverableColumn> columns = data.orderedColumns();
    List<Projects.DeliverableColumn> activeColumns =
        columns.stream().filter(column -> data.config().isActive(column)).toList();
    List<Projects.DeliverableColumn> countedColumns =
        activeColumns.stream().filter(Projects.DeliverableColumn::counts).toList();

    // The reader's own roles, resolved once. Every step on every checklist asks whether this
    // person may tick it, and asking per step would be a scan of the membership list per row.
    StepContext stepContext = stepContext(actor, access);

    Map<String, Modules.Cell> cellIndex = indexCells(data.cells());
    TicketIndex tickets = ticketIndex(actor, data, access);
    List<Views.SubModuleView> subModules =
        data.subModules().stream()
            .map(
                module ->
                    subModuleView(
                        module, data, access, columns, activeColumns, countedColumns, cellIndex,
                        stepContext, tickets))
            .toList();

    Map<UUID, String> subModuleLabels = new HashMap<>();
    data.subModules().forEach(module -> subModuleLabels.put(module.id(), module.label()));

    return new Snapshot(
        me(actor, access),
        new Snapshot.Org(data.tenant().id().toString(), data.tenant().name()),
        new Snapshot.ProjectRef(
            data.project().id().toString(),
            data.project().key(),
            data.project().name(),
            data.vocabulary().module(),
            data.vocabulary().subModule(),
            data.vocabulary().subActivity()),
        projectSummaries(actor, access, allProjects, subModuleCounts),
        configView(data, access, columns, subModules, tickets),
        subModules,
        auditViews(data.audit(), subModuleLabels),
        tickets.board(),
        libraryViews(data.library(), data.subModules()),
        roleViews(access),
        userViews(actor, access, data.tenant(), allProjects),
        memberViews(actor, access, data.project().id(), allProjects),
        invitationViews(actor, access, data.tenant(), data.project().id(), allProjects),
        stepLibraryViews(data, stepContext),
        inbox.stream()
            .map(
                notification ->
                    new Views.NotificationView(
                        notification.id().toString(),
                        notification.kind().wire(),
                        notification.title(),
                        notification.body(),
                        notification.link(),
                        iso(notification.createdAt()),
                        notification.isUnread(),
                        notification.projectId() == null
                            ? null
                            : notification.projectId().toString()))
            .toList(),
        (int) inbox.stream().filter(Notifications.Notification::isUnread).count(),
        driftView(data, columns, subModules, now),
        timingViews(data, activeColumns),
        stepTimingViews(data),
        myWork(data, access, subModules, actor.userId()),
        workView(data, access, actor),
        tickets.timing());
  }

  /**
   * The work log, leave and settings.
   *
   * <p>People who assign work see everybody's log; everybody else sees their own. Leave is seen
   * by everybody — the team needs to know who is away — but a leave note only by the person on
   * leave and people who assign work.
   */
  private static Views.WorkView workView(ProjectData data, AccessData access, Actor actor) {
    boolean manager = actor.can(PermissionKey.ASSIGNMENT_MANAGE);
    Work.Settings settings = data.work().settings();

    Map<UUID, String> names = new HashMap<>();
    access.users().forEach(user -> names.put(user.id(), user.displayName()));
    Map<UUID, Modules.SubModule> subModulesById = new HashMap<>();
    data.subModules().forEach(module -> subModulesById.put(module.id(), module));
    Map<UUID, String> subActivityNames = new HashMap<>();
    data.subActivities().forEach(sub -> subActivityNames.put(sub.id(), sub.name()));
    Map<UUID, String> stepNames = new HashMap<>();
    Map<UUID, String> definitionNames = new HashMap<>();
    data.steps().definitions().forEach(definition -> definitionNames.put(definition.id(), definition.name()));
    data.steps().entries().forEach(entry -> stepNames.put(entry.id(), definitionNames.get(entry.definitionId())));

    List<Views.WorkLogView> logs =
        data.work().logs().stream()
            .filter(log -> manager || log.userId().equals(actor.userId()))
            .filter(log -> subModulesById.containsKey(log.subModuleId()))
            .map(
                log -> {
                  String label = subModulesById.get(log.subModuleId()).label();
                  if (log.subActivityId() != null && subActivityNames.containsKey(log.subActivityId())) {
                    label = label + " → " + subActivityNames.get(log.subActivityId());
                  }
                  return new Views.WorkLogView(
                      log.id().toString(),
                      log.userId().toString(),
                      names.getOrDefault(log.userId(), "Former member"),
                      log.subModuleId().toString(),
                      log.subActivityId() == null ? null : log.subActivityId().toString(),
                      log.stepEntryId() == null ? null : log.stepEntryId().toString(),
                      log.stepEntryId() == null ? null : stepNames.get(log.stepEntryId()),
                      label,
                      iso(log.workDate()),
                      log.hours(),
                      log.summary(),
                      log.blocker(),
                      iso(log.createdAt()),
                      iso(log.updatedAt()),
                      log.userId().equals(actor.userId()));
                })
            .toList();

    List<Views.LeaveView> leave =
        data.work().leave().stream()
            .map(
                entry -> {
                  boolean mine = actor.userId().equals(entry.userId());
                  return new Views.LeaveView(
                      entry.id().toString(),
                      entry.userId() == null ? null : entry.userId().toString(),
                      entry.isHoliday() ? "Holiday" : names.getOrDefault(entry.userId(), "Former member"),
                      iso(entry.startDate()),
                      iso(entry.endDate()),
                      entry.type(),
                      entry.halfDay(),
                      manager || mine || entry.isHoliday() ? entry.note() : null,
                      entry.createdBy(),
                      mine);
                })
            .toList();

    return new Views.WorkView(
        new Views.WorkSettingsView(
            settings.hoursRequired(),
            settings.maxHoursPerDay(),
            settings.editWindowDays(),
            settings.quietAfterDays(),
            settings.workingDays().stream().sorted().map(java.time.DayOfWeek::getValue).toList(),
            settings.selfLeave(),
            settings.leaveTypes()),
        logs,
        leave,
        manager);
  }

  /**
   * The reader's assignments, soonest due first; undated after dated, done last.
   *
   * <p>Labels and readiness come from the sub-module views already built, so My work and the
   * matrix cannot disagree about how far along something is.
   */
  static List<Views.AssignmentView> myWork(
      ProjectData data, AccessData access, List<Views.SubModuleView> subModules, UUID readerId) {

    Map<UUID, Tenancy.Role> rolesById = new HashMap<>();
    access.roles().forEach(role -> rolesById.put(role.id(), role));
    Map<String, Views.SubModuleView> subModuleById = new HashMap<>();
    Map<String, String> parentOfSubActivity = new HashMap<>();
    Map<String, String> subActivityName = new HashMap<>();
    for (Views.SubModuleView view : subModules) {
      subModuleById.put(view.id(), view);
      for (Views.SubActivityView sub : view.subActivities()) {
        parentOfSubActivity.put(sub.id(), view.id());
        subActivityName.put(sub.id(), sub.name());
      }
    }

    return data.owners().stream()
        .filter(owner -> owner.userId().equals(readerId))
        .map(
            owner -> {
              String scopeId = owner.scopeId().toString();
              String subModuleId =
                  switch (owner.scopeType()) {
                    case SUB_MODULE -> scopeId;
                    case SUB_ACTIVITY -> parentOfSubActivity.get(scopeId);
                    case MODULE -> null;
                  };
              Views.SubModuleView parent = subModuleId == null ? null : subModuleById.get(subModuleId);
              String moduleName =
                  parent != null
                      ? parent.moduleName()
                      : data.config()
                          .moduleById(owner.scopeId())
                          .map(Modules.Module::name)
                          .orElse("");
              if (owner.scopeType() != Scope.MODULE && parent == null) {
                return null; // on something since deleted
              }
              if (owner.scopeType() == Scope.MODULE && moduleName.isEmpty()) {
                return null;
              }
              String label =
                  switch (owner.scopeType()) {
                    case MODULE -> moduleName;
                    case SUB_MODULE -> parent.moduleName() + " · " + parent.name();
                    case SUB_ACTIVITY ->
                        parent.moduleName() + " · " + parent.name() + " → "
                            + subActivityName.get(scopeId);
                  };
              int readiness =
                  parent != null
                      ? parent.readiness()
                      : (int)
                          Math.round(
                              subModules.stream()
                                  .filter(view -> view.moduleName().equals(moduleName))
                                  .mapToInt(Views.SubModuleView::readiness)
                                  .average()
                                  .orElse(0));
              String team =
                  owner.isOverall()
                      ? "Overall owner"
                      : Optional.ofNullable(rolesById.get(owner.roleId()))
                          .map(Tenancy.Role::name)
                          .orElse("a role that no longer exists");
              return new Views.AssignmentView(
                  owner.id().toString(),
                  owner.scopeType().wire(),
                  scopeId,
                  subModuleId,
                  moduleName,
                  label,
                  team,
                  owner.plannedStart() == null ? null : owner.plannedStart().toString(),
                  owner.dueDate() == null ? null : owner.dueDate().toString(),
                  owner.status().wire(),
                  iso(owner.startedAt()),
                  iso(owner.finishedAt()),
                  readiness,
                  parent != null && parent.closed());
            })
        .filter(java.util.Objects::nonNull)
        .sorted(
            Comparator.comparing((Views.AssignmentView view) -> "done".equals(view.status()))
                .thenComparing(
                    Views.AssignmentView::dueDate, Comparator.nullsLast(Comparator.naturalOrder())))
        .toList();
  }

  // ---------------------------------------------------------------------------
  // Sub-modules and cells
  // ---------------------------------------------------------------------------

  /** Keyed by (module, subActivity, column). The empty string stands in for a null subActivity. */
  private static String cellKey(UUID subModuleId, UUID subActivityId, String columnKey) {
    return subModuleId + "/" + (subActivityId == null ? "" : subActivityId) + ":" + columnKey;
  }

  private static Map<String, Modules.Cell> indexCells(List<Modules.Cell> cells) {
    Map<String, Modules.Cell> index = new HashMap<>();
    for (Modules.Cell cell : cells) {
      index.put(cellKey(cell.subModuleId(), cell.subActivityId(), cell.columnKey()), cell);
    }
    return index;
  }

  /** A cell nobody has touched does not exist in storage; it reads back as a blank. */
  private static Modules.Cell statusOf(
      Map<String, Modules.Cell> index, UUID subModuleId, UUID subActivityId, String columnKey) {
    return index.getOrDefault(
        cellKey(subModuleId, subActivityId, columnKey),
        new Modules.Cell(subModuleId, subActivityId, columnKey, StatusVocabulary.BLANK, null, null));
  }

  private Views.SubModuleView subModuleView(
      Modules.SubModule module,
      ProjectData data,
      AccessData access,
      List<Projects.DeliverableColumn> columns,
      List<Projects.DeliverableColumn> activeColumns,
      List<Projects.DeliverableColumn> countedColumns,
      Map<String, Modules.Cell> cellIndex,
      StepContext stepContext,
      TicketIndex tickets) {

    List<Modules.SubActivity> subs = data.subActivitiesOf(module.id());

    List<Views.SubActivityView> subActivityViews =
        subs.stream()
            .map(
                subActivity -> {
                  List<Views.CellView> cells =
                      columns.stream()
                          .map(
                              column -> {
                                Modules.Cell cell =
                                    statusOf(cellIndex, module.id(), subActivity.id(), column.key());
                                return new Views.CellView(
                                    column.key(),
                                    cell.status(),
                                    false,
                                    0,
                                    cell.changedBy(),
                                    iso(cell.changedAt()));
                              })
                          .toList();

                  List<String> counted =
                      countedColumns.stream()
                          .map(column -> statusIn(cells, column.key()))
                          .toList();

                  return new Views.SubActivityView(
                      subActivity.id().toString(),
                      subActivity.name(),
                      StatusVocabulary.readiness(counted),
                      cells,
                      stepListViews(data, stepContext, Scope.SUB_ACTIVITY, subActivity.id()),
                      ownerViews(data, access, Scope.SUB_ACTIVITY, subActivity.id()),
                      threadViews(data, tickets, Scope.SUB_ACTIVITY, subActivity.id()));
                })
            .toList();

    List<Views.CellView> cells =
        columns.stream()
            .map(
                column -> {
                  if (!subs.isEmpty()) {
                    // Derived, never stored — and read-only in the UI for exactly that reason.
                    String status =
                        StatusVocabulary.rollUp(
                            subs.stream()
                                .map(
                                    subActivity ->
                                        statusOf(cellIndex, module.id(), subActivity.id(), column.key())
                                            .status())
                                .toList());
                    return new Views.CellView(column.key(), status, true, subs.size(), null, null);
                  }
                  Modules.Cell cell = statusOf(cellIndex, module.id(), null, column.key());
                  return new Views.CellView(
                      column.key(), cell.status(), false, 0, cell.changedBy(), iso(cell.changedAt()));
                })
            .toList();

    int percent =
        StatusVocabulary.readiness(
            countedColumns.stream().map(column -> statusIn(cells, column.key())).toList());

    Optional<Modules.Run> run =
        data.runs().stream().filter(candidate -> candidate.subModuleId().equals(module.id())).findFirst();

    return new Views.SubModuleView(
        module.id().toString(),
        module.moduleName(),
        module.name(),
        module.fniTargetDate() == null ? null : module.fniTargetDate().toString(),
        module.isClosed(),
        module.fniClosedBy(),
        percent,
        StatusVocabulary.stageIndex(percent, data.config().stages().size()),
        countedColumns.stream()
            .filter(column -> !StatusVocabulary.isSettled(statusIn(cells, column.key())))
            .map(Projects.DeliverableColumn::displayLabel)
            .toList(),
        (int)
            activeColumns.stream()
                .filter(column -> StatusVocabulary.BLANK.equals(statusIn(cells, column.key())))
                .count(),
        cells,
        subActivityViews,
        data.linksOf(module.id()).stream()
            .map(
                link ->
                    new Views.LinkView(link.id().toString(), link.type(), link.label(), link.url()))
            .toList(),
        stepListViews(data, stepContext, Scope.SUB_MODULE, module.id()),
        ownerViews(data, access, Scope.SUB_MODULE, module.id()),
        threadViews(data, tickets, Scope.SUB_MODULE, module.id()),
        run.map(
                value ->
                    new Views.RunView(value.childReqId(), value.phases(), value.artifacts()))
            .orElse(null),
        processViews(module, subs, data, stepContext, activeColumns, cellIndex));
  }

  /** Every active stage on one sub-module, with the reader's right to mark each. */
  private static List<Views.ProcessStepView> processViews(
      Modules.SubModule module,
      List<Modules.SubActivity> subs,
      ProjectData data,
      StepContext context,
      List<Projects.DeliverableColumn> activeColumns,
      Map<String, Modules.Cell> cellIndex) {

    List<io.mtms.domain.model.Process.Stage> stages = data.process().activeStages();
    if (stages.isEmpty()) {
      return List.of();
    }
    java.time.LocalDate today = java.time.LocalDate.now();
    Set<String> live =
        activeColumns.stream()
            .map(Projects.DeliverableColumn::key)
            .collect(java.util.stream.Collectors.toSet());
    boolean open = !module.isClosed();
    boolean assigned = open && isAssigned(context.userId(), module, subs, data);
    return stages.stream()
        .map(
            stage -> {
              io.mtms.domain.model.Process.Progress progress =
                  data.process().progressOf(module.projectId(), module.id(), stage.id());
              List<String> tracked = stage.trackedKeys(live);
              if (!tracked.isEmpty()) {
                // The cells it follows: on each sub-activity when there are any (the sub-module
                // row is then a roll-up and stores nothing), otherwise on the sub-module itself.
                List<Modules.Cell> required = new java.util.ArrayList<>();
                List<Modules.Cell> optional = new java.util.ArrayList<>();
                for (String key : tracked) {
                  List<Modules.Cell> into = stage.requires(key) ? required : optional;
                  if (subs.isEmpty()) {
                    into.add(statusOf(cellIndex, module.id(), null, key));
                  } else {
                    subs.forEach(sub -> into.add(statusOf(cellIndex, module.id(), sub.id(), key)));
                  }
                }
                progress =
                    progress.tracked(
                        io.mtms.domain.model.Process.track(
                            required, optional, java.time.ZoneId.systemDefault()));
              }
              boolean canMark =
                  open
                      && (context.manager()
                          || (stage.roleId() != null
                              ? context.roleIds().contains(stage.roleId())
                              : context.updatesDeliverables() || assigned));
              return new Views.ProcessStepView(
                  stage.id().toString(),
                  stage.name(),
                  stage.description(),
                  stage.roleId() == null ? null : stage.roleId().toString(),
                  stage.roleId() == null ? null : context.roleNamesById().get(stage.roleId()),
                  progress.status().wire(),
                  progress.plannedDate() == null ? null : progress.plannedDate().toString(),
                  progress.doneDate() == null ? null : progress.doneDate().toString(),
                  progress.doneBy(),
                  progress.note(),
                  progress.updatedBy(),
                  iso(progress.updatedAt()),
                  progress.daysLate(today),
                  canMark,
                  !tracked.isEmpty());
            })
        .toList();
  }

  /** Assigned on the sub-module, one of its sub-activities, or its module. */
  private static boolean isAssigned(
      UUID userId, Modules.SubModule module, List<Modules.SubActivity> subs, ProjectData data) {
    Set<UUID> subIds =
        subs.stream().map(Modules.SubActivity::id).collect(java.util.stream.Collectors.toSet());
    UUID moduleId =
        data.config().moduleNamed(module.moduleName()).map(Modules.Module::id).orElse(null);
    return data.owners().stream()
        .filter(owner -> owner.userId().equals(userId))
        .anyMatch(
            owner ->
                (owner.scopeType() == Scope.SUB_MODULE && owner.scopeId().equals(module.id()))
                    || (owner.scopeType() == Scope.SUB_ACTIVITY && subIds.contains(owner.scopeId()))
                    || (owner.scopeType() == Scope.MODULE && owner.scopeId().equals(moduleId)));
  }

  private static String statusIn(List<Views.CellView> cells, String columnKey) {
    return cells.stream()
        .filter(cell -> cell.columnKey().equals(columnKey))
        .map(Views.CellView::status)
        .findFirst()
        .orElse(StatusVocabulary.BLANK);
  }

  // ---------------------------------------------------------------------------
  // The remaining panes
  // ---------------------------------------------------------------------------

  private Snapshot.Me me(Actor actor, AccessData access) {
    return new Snapshot.Me(
        actor.userId().toString(),
        actor.displayName(),
        actor.email(),
        List.copyOf(actor.roleKeys()),
        actor.permissions().stream().map(PermissionKey::wire).sorted().toList(),
        actor.isSuperAdmin(),
        canCreateProjects(actor, access),
        organisationPermissions(actor, access),
        List.of(),
        0);
  }

  /**
   * What this person holds across the whole organisation, as opposed to {@code permissions},
   * which also counts the role on the open project.
   *
   * <p>Everything under /organisation/, every role edit and every password reset requires the
   * grant organisation-wide — see {@code AccessUseCases.requireOrganisationPermission}. A
   * project administrator holds every key on their own project, so reading {@code permissions}
   * would draw controls the service then refuses.
   */
  private List<String> organisationPermissions(Actor actor, AccessData access) {
    if (actor.isSuperAdmin()) {
      return java.util.Arrays.stream(PermissionKey.values()).map(PermissionKey::wire).sorted().toList();
    }

    Map<UUID, Tenancy.Role> roleById = new HashMap<>();
    access.roles().forEach(role -> roleById.put(role.id(), role));

    return access.memberships().stream()
        .filter(membership -> membership.userId().equals(actor.userId()))
        .filter(membership -> membership.projectId() == null)
        .map(membership -> roleById.get(membership.roleId()))
        .filter(java.util.Objects::nonNull)
        .flatMap(role -> role.permissions().stream())
        .map(PermissionKey::wire)
        .distinct()
        .sorted()
        .toList();
  }

  /**
   * The same rule {@code ProjectUseCases.requireOrganisationAdministrator} enforces, computed
   * once here so the screen and the service cannot disagree.
   *
   * <p>Only memberships with no project count. A role granted on one project says nothing about
   * the organisation, and a new project belongs to the organisation rather than to any existing
   * one.
   */
  private boolean canCreateProjects(Actor actor, AccessData access) {
    if (actor.isSuperAdmin()) {
      return true;
    }

    Map<UUID, Tenancy.Role> roleById = new HashMap<>();
    access.roles().forEach(role -> roleById.put(role.id(), role));

    return access.memberships().stream()
        .filter(membership -> membership.userId().equals(actor.userId()))
        .filter(membership -> membership.projectId() == null)
        .map(membership -> roleById.get(membership.roleId()))
        .filter(java.util.Objects::nonNull)
        .anyMatch(role -> role.permissions().contains(PermissionKey.PROJECT_CREATE));
  }

  /**
   * The project switcher.
   *
   * <p>Only the projects this person can actually open. Listing the organisation's whole set was
   * the other half of the landing bug: somebody administering one project saw every other one in
   * the switcher, and picking any of them bounced them straight back — the names of projects they
   * have nothing to do with, offered as if they were theirs.
   *
   * <p>A membership with no project is organisation-wide and reaches all of them, which is what
   * keeps an org-wide admin seeing the full list. A super admin likewise: they are above tenancy
   * and the console they work in depends on seeing everything.
   */
  private List<Snapshot.ProjectSummary> projectSummaries(
      Actor actor,
      AccessData access,
      List<Projects.Project> projects,
      Map<UUID, Integer> subModuleCounts) {

    Set<UUID> reachable =
        access.memberships().stream()
            .filter(membership -> membership.userId().equals(actor.userId()))
            .map(Tenancy.Membership::projectId)
            .collect(java.util.stream.Collectors.toSet());

    boolean everything = actor.isSuperAdmin() || reachable.contains(null);

    return projects.stream()
        .filter(project -> !project.archived())
        .filter(project -> everything || reachable.contains(project.id()))
        .map(
            project ->
                new Snapshot.ProjectSummary(
                    project.id().toString(),
                    project.key(),
                    project.name(),
                    project.configured(),
                    subModuleCounts.getOrDefault(project.id(), 0)))
        .toList();
  }

  /**
   * How long each column takes, from the ticks.
   *
   * <p>Active columns only. A switched-off environment is not part of the process any more, and
   * reporting how long its columns used to take would describe a process nobody follows.
   *
   * <p>"Done" is read from the project's own vocabulary rather than assumed: a project defines
   * which statuses mean finished, and a hard-coded "done" here would silently report nothing for
   * a team whose column says "Loaded in prod".
   */
  private List<Views.ColumnTimingView> timingViews(
      ProjectData data, List<Projects.DeliverableColumn> activeColumns) {

    Set<String> done =
        activeColumns.stream()
            .flatMap(column -> column.allowed().stream())
            .filter(status -> StatusVocabulary.toneOf(status) == StatusVocabulary.Tone.DONE)
            .collect(java.util.stream.Collectors.toSet());

    return Timing.perColumn(activeColumns, data.subModules(), data.cells(), done).stream()
        .map(
            timing ->
                new Views.ColumnTimingView(
                    timing.columnKey(),
                    timing.label(),
                    timing.medianDays(),
                    timing.meanDays(),
                    timing.addedDays(),
                    timing.measured(),
                    timing.outstanding()))
        .toList();
  }

  /**
   * How long each step takes, from the append-only event history.
   *
   * <p>The accurate half of the timing figures. The column ones read the cells, which keep only
   * their last change; this reads transitions that are never rewritten, so a step ticked,
   * un-ticked and ticked again reports two durations rather than one long span.
   *
   * <p>Only steps that have been finished at least once. A library of thirty steps where two have
   * ever been ticked should show two rows, not twenty-eight dashes.
   */
  private List<Views.StepTimingView> stepTimingViews(ProjectData data) {
    return Timing.perStep(
            data.steps().definitions(),
            data.steps().lists(),
            data.steps().entries(),
            data.steps().doneTransitions())
        .stream()
        .filter(timing -> timing.completions() > 0)
        .map(
            timing ->
                new Views.StepTimingView(
                    timing.definitionId().toString(),
                    timing.name(),
                    timing.medianDays(),
                    timing.meanDays(),
                    timing.completions(),
                    timing.outstanding()))
        .toList();
  }

  private Views.ConfigView configView(
      ProjectData data,
      AccessData access,
      List<Projects.DeliverableColumn> columns,
      List<Views.SubModuleView> subModules,
      TicketIndex tickets) {

    List<Views.ColumnView> columnViews =
        columns.stream()
            .map(
                column ->
                    Views.ColumnView.of(
                        column, offVocabularyCount(data, column), data.config().isActive(column)))
            .toList();

    return new Views.ConfigView(
        columnViews,
        moduleViews(data, access, subModules, tickets),
        data.config().moduleNames(),
        data.config().stages(),
        data.config().linkTypes(),
        data.config().environments(),
        DEFECT_PHASES,
        processStageViews(data, access),
        tickets.stages(),
        data.tickets().settings() == null
            ? Tickets.DEFAULT_DELAY_CAUSES
            : data.tickets().settings().delayCauses());
  }

  private static List<Views.ProcessStageView> processStageViews(ProjectData data, AccessData access) {
    Map<UUID, String> names = new HashMap<>();
    access.roles().forEach(role -> names.put(role.id(), role.name()));
    return data.process().stages().stream()
        .sorted(
            java.util.Comparator.comparing(io.mtms.domain.model.Process.Stage::isArchived)
                .thenComparingInt(io.mtms.domain.model.Process.Stage::orderIndex)
                .thenComparing(io.mtms.domain.model.Process.Stage::name))
        .map(
            stage ->
                new Views.ProcessStageView(
                    stage.id().toString(),
                    stage.name(),
                    stage.description(),
                    stage.roleId() == null ? null : stage.roleId().toString(),
                    stage.roleId() == null ? null : names.get(stage.roleId()),
                    stage.orderIndex(),
                    stage.isArchived(),
                    stage.columnKeys(),
                    stage.optionalKeys()))
        .toList();
  }

  /**
   * The topics raised on one thing, with everything said on them.
   *
   * <p>Whole threads rather than a count plus a fetch. A discussion on one sub-module is a
   * handful of comments, and the alternative is a request per thread the moment somebody opens
   * the screen — which is the N+1 this projection exists to avoid, for a saving of nothing.
   * Built once in {@link #ticketIndex}; this only picks out the ones on {@code scopeId}.
   */
  private static List<Views.ThreadView> threadViews(
      ProjectData data, TicketIndex tickets, Scope scopeType, UUID scopeId) {
    return data.discussions().threadsOn(scopeType, scopeId).stream()
        .map(thread -> tickets.byThread().get(thread.id()))
        .filter(java.util.Objects::nonNull)
        .toList();
  }

  /**
   * Every live thread as a ticket, the stages with their counts, and time in each stage.
   *
   * @param byThread every live thread's view, for the module, sub-module and sub-activity lists.
   * @param board the same views, newest first.
   */
  private record TicketIndex(
      Map<UUID, Views.ThreadView> byThread,
      List<Views.ThreadView> board,
      List<Views.TicketStageView> stages,
      List<Views.TicketTimingView> timing) {}

  private TicketIndex ticketIndex(Actor actor, ProjectData data, AccessData access) {
    TicketData ticketData = data.tickets();
    List<Tickets.Stage> ordered = ticketData.orderedStages();
    Map<UUID, Tickets.Stage> stagesById = ticketData.stagesById();
    // A thread with no stage yet — raised before tickets, or on a store that has not numbered
    // it — sits in the first open stage, which is where the server puts it the moment it is
    // touched.
    Tickets.Stage firstOpen =
        ordered.stream()
            .filter(stage -> !stage.isArchived() && stage.category() == Tickets.Category.OPEN)
            .findFirst()
            .orElse(ordered.isEmpty() ? null : ordered.get(0));

    Map<UUID, Tickets.Ticket> ticketsByThread = new HashMap<>();
    ticketData.tickets().forEach(ticket -> ticketsByThread.put(ticket.threadId(), ticket));
    Map<UUID, List<Views.TicketEventView>> history = new HashMap<>();
    ticketData.events().stream()
        .sorted(Comparator.comparing(Tickets.Event::at))
        .forEach(
            event ->
                history
                    .computeIfAbsent(event.threadId(), key -> new ArrayList<>())
                    .add(
                        new Views.TicketEventView(
                            event.id().toString(),
                            event.kind().wire(),
                            event.what(),
                            event.byName(),
                            iso(event.at()))));
    List<Tickets.Spell> spells = Tickets.spells(ticketData.events());
    Map<UUID, Instant> inStageSince = new HashMap<>();
    spells.stream()
        .filter(spell -> spell.end() == null)
        .forEach(spell -> inStageSince.put(spell.threadId(), spell.start()));

    Map<UUID, String> userNames = new HashMap<>();
    access.users().forEach(user -> userNames.put(user.id(), user.displayName()));
    Map<UUID, Modules.SubModule> subModules = new HashMap<>();
    data.subModules().forEach(module -> subModules.put(module.id(), module));
    Map<UUID, Modules.SubActivity> subActivities = new HashMap<>();
    data.subActivities().forEach(sub -> subActivities.put(sub.id(), sub));
    Map<UUID, String> moduleNames = new HashMap<>();
    data.config().modules().forEach(module -> moduleNames.put(module.id(), module.name()));

    Map<UUID, List<Discussions.Comment>> commentsByThread = new HashMap<>();
    data.discussions().comments().stream()
        .filter(comment -> comment.archivedAt() == null)
        .sorted(Comparator.comparing(Discussions.Comment::createdAt))
        .forEach(
            comment ->
                commentsByThread.computeIfAbsent(comment.threadId(), key -> new ArrayList<>()).add(comment));
    Map<UUID, Set<UUID>> mentionsByComment = new HashMap<>();
    data.discussions()
        .mentions()
        .forEach(
            mention ->
                mentionsByComment
                    .computeIfAbsent(mention.commentId(), key -> new HashSet<>())
                    .add(mention.userId()));

    UUID reader = actor.userId();
    boolean manager = actor.can(PermissionKey.TICKET_MANAGE);
    boolean configures = actor.can(PermissionKey.PROJECT_CONFIG);
    Map<UUID, Integer> perStage = new HashMap<>();
    Map<UUID, Views.ThreadView> byThread = new LinkedHashMap<>();

    data.discussions().threads().stream()
        .filter(thread -> !thread.isArchived())
        .sorted(Comparator.comparing(Discussions.Thread::createdAt).reversed())
        .forEach(
            thread -> {
              Tickets.Ticket ticket = ticketsByThread.get(thread.id());
              Tickets.Stage found =
                  ticket == null || ticket.stageId() == null ? null : stagesById.get(ticket.stageId());
              Tickets.Stage stage = found == null ? firstOpen : found;
              if (stage != null) {
                perStage.merge(stage.id(), 1, Integer::sum);
              }

              List<Views.ThreadCommentView> comments =
                  commentsByThread.getOrDefault(thread.id(), List.of()).stream()
                      .map(
                          comment ->
                              new Views.ThreadCommentView(
                                  comment.id().toString(),
                                  comment.authorName(),
                                  comment.body(),
                                  iso(comment.createdAt()),
                                  reader.equals(comment.authorId()),
                                  mentionsByComment.getOrDefault(comment.id(), Set.of()).contains(reader)))
                      .toList();

              String scopeLabel;
              String moduleName;
              UUID subModuleId;
              switch (thread.scopeType()) {
                case SUB_MODULE -> {
                  Modules.SubModule module = subModules.get(thread.scopeId());
                  scopeLabel = module == null ? "—" : module.label();
                  moduleName = module == null ? null : module.moduleName();
                  subModuleId = thread.scopeId();
                }
                case SUB_ACTIVITY -> {
                  Modules.SubActivity sub = subActivities.get(thread.scopeId());
                  Modules.SubModule module = sub == null ? null : subModules.get(sub.subModuleId());
                  scopeLabel =
                      sub == null ? "—" : (module == null ? "" : module.label() + " · ") + sub.name();
                  moduleName = module == null ? null : module.moduleName();
                  subModuleId = sub == null ? null : sub.subModuleId();
                }
                default -> {
                  scopeLabel = moduleNames.getOrDefault(thread.scopeId(), "—");
                  moduleName = moduleNames.get(thread.scopeId());
                  subModuleId = null;
                }
              }

              UUID assigneeId = ticket == null ? null : ticket.assigneeId();
              String key = ticket == null ? null : ticket.ticketKey();
              boolean opener = reader.equals(thread.createdBy());
              byThread.put(
                  thread.id(),
                  new Views.ThreadView(
                      thread.id().toString(),
                      thread.topic(),
                      thread.createdByName(),
                      iso(thread.createdAt()),
                      opener,
                      comments.stream().anyMatch(Views.ThreadCommentView::mentionsMe),
                      comments,
                      ticket == null ? 0 : ticket.number(),
                      ticket == null ? Tickets.Type.QUESTION.wire() : ticket.type().wire(),
                      stage == null ? null : stage.id().toString(),
                      stage == null ? null : stage.label(),
                      stage == null ? Tickets.Category.OPEN.wire() : stage.category().wire(),
                      assigneeId == null ? null : assigneeId.toString(),
                      assigneeId == null ? null : userNames.getOrDefault(assigneeId, "Former member"),
                      ticket == null ? null : ticket.severity(),
                      ticket == null || ticket.dueDate() == null ? null : ticket.dueDate().toString(),
                      ticket == null ? null : iso(ticket.resolvedAt()),
                      ticket == null ? null : ticket.delayDays(),
                      ticket == null ? null : ticket.cause(),
                      key,
                      key == null || key.isBlank() ? null : ticketBaseUrl + "/" + key,
                      ticket == null ? null : ticket.childReqId(),
                      ticket == null ? null : ticket.phase(),
                      iso(inStageSince.getOrDefault(thread.id(), thread.createdAt())),
                      thread.scopeType().wire(),
                      thread.scopeId().toString(),
                      scopeLabel,
                      moduleName,
                      subModuleId == null ? null : subModuleId.toString(),
                      manager || (assigneeId != null && reader.equals(assigneeId)),
                      manager,
                      manager || opener,
                      manager || opener || configures,
                      history.getOrDefault(thread.id(), List.of())));
            });

    List<Views.TicketStageView> stageViews =
        ordered.stream()
            .map(
                stage ->
                    new Views.TicketStageView(
                        stage.id().toString(),
                        stage.label(),
                        stage.category().wire(),
                        stage.orderIndex(),
                        stage.isArchived(),
                        perStage.getOrDefault(stage.id(), 0)))
            .toList();

    // Finished stays only: a ticket still sitting in a stage has not said how long that stage
    // takes, and counting it as "so far" would make a stage look quicker the more is stuck in it.
    Map<UUID, List<Double>> finished = new HashMap<>();
    spells.stream()
        .filter(spell -> spell.end() != null && byThread.containsKey(spell.threadId()))
        .forEach(
            spell ->
                finished.computeIfAbsent(spell.stageId(), key -> new ArrayList<>()).add(spell.days(spell.end())));
    List<Views.TicketTimingView> timing =
        ordered.stream()
            .filter(
                stage ->
                    !stage.isArchived()
                        || perStage.containsKey(stage.id())
                        || finished.containsKey(stage.id()))
            .map(
                stage -> {
                  List<Double> days = finished.getOrDefault(stage.id(), List.of());
                  Double median = Tickets.median(days);
                  return new Views.TicketTimingView(
                      stage.id().toString(),
                      stage.label(),
                      stage.category().wire(),
                      median == null ? null : Math.round(median * 10) / 10.0,
                      days.size(),
                      perStage.getOrDefault(stage.id(), 0));
                })
            .toList();

    return new TicketIndex(byThread, List.copyOf(byThread.values()), stageViews, timing);
  }

  /**
   * The owners of one thing, grouped by team, overall first.
   *
   * <p>Built from the roles and the users already in hand rather than a join, because the
   * projection holds both and a query per sub-module is the N+1 this whole read exists to avoid.
   *
   * <p>A group whose role has since been hidden is still shown, with the role's name. Hiding a
   * role stops it being offered; it does not un-assign the people who already own things for it,
   * and quietly dropping them from the screen would be the app deciding that work was never
   * owned.
   */
  private static List<Views.OwnerGroupView> ownerViews(
      ProjectData data, AccessData access, Scope scopeType, UUID scopeId) {

    List<Owners.Owner> rows = data.ownersOf(scopeType, scopeId);
    if (rows.isEmpty()) {
      return List.of();
    }

    Map<UUID, Tenancy.User> usersById = new HashMap<>();
    access.users().forEach(user -> usersById.put(user.id(), user));
    Map<UUID, Tenancy.Role> rolesById = new HashMap<>();
    access.roles().forEach(role -> rolesById.put(role.id(), role));

    // LinkedHashMap: the overall group is inserted first and stays first. It is the one to read
    // when you do not yet know which team's problem it is.
    Map<String, List<Views.OwnerView>> grouped = new LinkedHashMap<>();
    Map<String, String> labels = new LinkedHashMap<>();

    rows.stream()
        .sorted(Comparator.comparing(Owners.Owner::isOverall).reversed())
        .forEach(
            owner -> {
              String key = owner.isOverall() ? "" : owner.roleId().toString();
              labels.computeIfAbsent(
                  key,
                  ignored ->
                      owner.isOverall()
                          ? "Overall owner"
                          : Optional.ofNullable(rolesById.get(owner.roleId()))
                              .map(Tenancy.Role::name)
                              .orElse("a role that no longer exists"));

              Tenancy.User user = usersById.get(owner.userId());
              grouped
                  .computeIfAbsent(key, ignored -> new ArrayList<>())
                  .add(
                      new Views.OwnerView(
                          owner.id().toString(),
                          owner.userId().toString(),
                          user == null ? "a removed account" : user.displayName(),
                          user == null ? "" : user.email(),
                          owner.plannedStart() == null ? null : owner.plannedStart().toString(),
                          owner.dueDate() == null ? null : owner.dueDate().toString(),
                          owner.status().wire(),
                          iso(owner.startedAt()),
                          iso(owner.finishedAt()),
                          owner.cascadeDown()));
            });

    return grouped.entrySet().stream()
        .map(
            entry ->
                new Views.OwnerGroupView(
                    entry.getKey().isEmpty() ? null : entry.getKey(),
                    labels.get(entry.getKey()),
                    List.copyOf(entry.getValue())))
        .toList();
  }

  /**
   * The modules, with their counts.
   *
   * <p>Counted here rather than on the client because two screens want the same numbers and a
   * second implementation of "in prod" is a second definition of finished. It is the matrix's
   * own: every counted deliverable done.
   */
  private static List<Views.ModuleView> moduleViews(
      ProjectData data, AccessData access, List<Views.SubModuleView> subModules, TicketIndex tickets) {

    return data.config().modules().stream()
        .map(
            module -> {
              List<Views.SubModuleView> rows =
                  subModules.stream()
                      .filter(row -> row.moduleName().equals(module.name()))
                      .toList();

              return new Views.ModuleView(
                  module.id().toString(),
                  module.name(),
                  module.description(),
                  module.orderIndex(),
                  rows.size(),
                  (int) rows.stream().filter(row -> row.readiness() == 100).count(),
                  rows.isEmpty()
                      ? 0
                      : (int)
                          Math.round(
                              rows.stream().mapToInt(Views.SubModuleView::readiness).average().orElse(0)),
                  ownerViews(data, access, Scope.MODULE, module.id()),
                  threadViews(data, tickets, Scope.MODULE, module.id()));
            })
        .toList();
  }

  /**
   * Cells holding a status their column no longer allows.
   *
   * <p>Blanks are never counted: a blank is not a status, so it cannot be off-vocabulary. That
   * exclusion matters — without it every unfilled cell in a project would be reported as a
   * problem the moment somebody edited a column.
   */
  private static int offVocabularyCount(ProjectData data, Projects.DeliverableColumn column) {
    return (int)
        data.cells().stream()
            .filter(cell -> cell.columnKey().equals(column.key()))
            .filter(cell -> !StatusVocabulary.BLANK.equals(cell.status()))
            .filter(cell -> !column.allowed().contains(cell.status()))
            .filter(cell -> !StatusVocabulary.NOT_REQUIRED.equals(cell.status()))
            .count();
  }

  private List<Views.AuditView> auditViews(
      List<Audit.AuditEntry> entries, Map<UUID, String> subModuleLabels) {
    return entries.stream()
        .sorted(Comparator.comparing(Audit.AuditEntry::at).reversed())
        .map(
            entry ->
                new Views.AuditView(
                    entry.id().toString(),
                    entry.scope().wire(),
                    entry.subModuleId() == null ? null : entry.subModuleId().toString(),
                    entry.subModuleId() == null
                        ? "—"
                        : subModuleLabels.getOrDefault(entry.subModuleId(), "—"),
                    entry.label(),
                    entry.what(),
                    entry.who(),
                    iso(entry.at())))
        .toList();
  }

  private List<Views.LibraryView> libraryViews(
      List<Modules.LibraryEntry> library, List<Modules.SubModule> projectSubModules) {
    return library.stream()
        .map(
            entry ->
                new Views.LibraryView(
                    entry.id().toString(),
                    entry.moduleName(),
                    entry.name(),
                    entry.version(),
                    entry.subActivityNames().size(),
                    entry.usedInProjects(),
                    projectSubModules.stream()
                        .anyMatch(
                            module ->
                                module.moduleName().equals(entry.moduleName())
                                    && module.name().equals(entry.name()))))
        .toList();
  }

  /**
   * The roles, hidden ones included.
   *
   * <p>A hidden role is still sent. It has to be: memberships, step gates and owner rows already
   * point at it and would otherwise render as a bare uuid, and an administrator needs something
   * to click to bring it back. What changes is that every <em>picker</em> filters on the flag —
   * which is a decision the client makes, from one field, rather than the server sending two
   * different lists and the screens guessing which one they wanted.
   */
  private List<Views.RoleView> roleViews(AccessData access) {
    Map<UUID, String> namesById =
        access.users().stream()
            .collect(java.util.stream.Collectors.toMap(Tenancy.User::id, Tenancy.User::displayName));

    return access.roles().stream()
        .sorted(
            Comparator.comparing(Tenancy.Role::isHidden)
                .thenComparing(Tenancy.Role::name, String.CASE_INSENSITIVE_ORDER))
        .map(
            role -> {
              List<String> holderNames =
                  access.memberships().stream()
                      .filter(membership -> membership.roleId().equals(role.id()))
                      .map(Tenancy.Membership::userId)
                      .distinct()
                      .map(namesById::get)
                      .filter(java.util.Objects::nonNull)
                      .sorted(String.CASE_INSENSITIVE_ORDER)
                      .toList();
              return new Views.RoleView(
                  role.id().toString(),
                  role.key(),
                  role.name(),
                  role.note(),
                  role.permissions().stream().map(PermissionKey::wire).sorted().toList(),
                  role.isSystem(),
                  role.isHidden(),
                  holderNames.size(),
                  holderNames);
            })
        .toList();
  }

  /**
   * Everybody in the organisation, including the people who have been removed.
   *
   * <p><strong>Removed accounts are listed.</strong> They were filtered out here until 21 Sept,
   * which had a consequence nobody intended: removing somebody made them vanish from the only
   * screen that could put them back, so the act was irreversible through the interface that
   * performed it. They now appear with a {@code removed} status and a Restore button.
   *
   * <p>That is the same rule the rest of this application follows for hidden roles and closed
   * sub-modules — the record stands, the state changes — and it is why nothing here deletes.
   */
  private List<Views.OrgUserView> userViews(
      Actor actor, AccessData access, Tenancy.Tenant tenant, List<Projects.Project> projects) {

    Map<UUID, Tenancy.Role> roleById = new HashMap<>();
    access.roles().forEach(role -> roleById.put(role.id(), role));

    // What the reader holds organisation-wide — the bar AccessUseCases.requireNotOutranked
    // holds a target's permissions against.
    Set<String> readerHolds = new HashSet<>(organisationPermissions(actor, access));

    return access.users().stream()
        .map(
            user -> {
              List<Tenancy.Membership> memberships =
                  access.memberships().stream()
                      .filter(membership -> membership.userId().equals(user.id()))
                      .toList();

              Optional<Tenancy.Membership> orgWide =
                  memberships.stream().filter(m -> m.projectId() == null).findFirst();

              boolean removed = user.status() == Tenancy.UserStatus.DEACTIVATED;
              boolean self = user.id().equals(actor.userId());
              boolean protectedSuperAdmin = user.isSuperAdmin() && !actor.isSuperAdmin();
              boolean outranked =
                  !actor.isSuperAdmin()
                      && !self
                      && (user.isSuperAdmin()
                          || memberships.stream()
                              .map(m -> roleById.get(m.roleId()))
                              .filter(java.util.Objects::nonNull)
                              .flatMap(role -> role.permissions().stream())
                              .map(PermissionKey::wire)
                              .anyMatch(key -> !readerHolds.contains(key)));

              // The same three refusals the use case enforces, in the same order, so the
              // disabled control and the error it would have produced never disagree. They are
              // stated here as well as there because a rule that only exists on the server is a
              // control that looks available and is not.
              String lockedReason =
                  self
                      ? "You cannot remove yourself from the organisation"
                      : protectedSuperAdmin
                          ? user.displayName()
                              + " is a platform super administrator — only another super"
                              + " administrator can remove them"
                          : removed
                              ? user.displayName() + " is already removed"
                              : outranked
                                  ? user.displayName()
                                      + " holds permissions you do not — only somebody with at"
                                      + " least their access can remove them"
                                  : null;

              return new Views.OrgUserView(
                  user.id().toString(),
                  user.displayName(),
                  user.email(),
                  memberships.stream()
                      .map(
                          membership ->
                              Optional.ofNullable(roleById.get(membership.roleId()))
                                  .map(Tenancy.Role::name)
                                  .orElse("—"))
                      .reduce((a, b) -> a + ", " + b)
                      .orElse(""),
                  memberships.stream()
                      .map(membership -> projectName(membership.projectId(), tenant, projects))
                      .reduce((a, b) -> a + ", " + b)
                      .orElse(""),
                  removed ? "removed" : user.status().name().toLowerCase(),
                  orgWide.map(m -> m.id().toString()).orElse(null),
                  orgWide.map(m -> m.roleId().toString()).orElse(null),
                  (int) memberships.stream().filter(m -> m.projectId() != null).count(),
                  user.isSuperAdmin(),
                  lockedReason == null,
                  lockedReason,
                  outranked);
            })
        .toList();
  }

  /**
   * Who can see the project currently open — the per-project memberships plus the
   * organisation-wide ones, which apply everywhere and are therefore listed but not editable
   * from a project screen.
   */
  private List<Views.MemberView> memberViews(
      Actor actor, AccessData access, UUID projectId, List<Projects.Project> projects) {

    Map<UUID, Tenancy.Role> roleById = new HashMap<>();
    access.roles().forEach(role -> roleById.put(role.id(), role));
    Map<UUID, Tenancy.User> userById = new HashMap<>();
    access.users().forEach(user -> userById.put(user.id(), user));
    // An Org admin places people on projects whatever they can do there. Same rule as the server.
    boolean oversees = organisationPermissions(actor, access).contains("org.monitor");

    return access.memberships().stream()
        .filter(
            membership ->
                membership.projectId() == null || membership.projectId().equals(projectId))
        .map(
            membership -> {
              Tenancy.User user = userById.get(membership.userId());
              boolean orgWide = membership.projectId() == null;
              boolean self = membership.userId().equals(actor.userId());
              // Same rule as AccessUseCases.requireNotOutrankedOnProject, so the control is
              // disabled exactly when the server would refuse it.
              boolean outranked =
                  !actor.isSuperAdmin()
                      && !self
                      && user != null
                      && (user.isSuperAdmin()
                          || !oversees && access.memberships().stream()
                              .filter(m -> m.userId().equals(user.id()))
                              .filter(m -> m.projectId() == null || m.projectId().equals(projectId))
                              .map(m -> roleById.get(m.roleId()))
                              .filter(java.util.Objects::nonNull)
                              .flatMap(role -> role.permissions().stream())
                              .anyMatch(key -> !actor.permissions().contains(key)));

              return new Views.MemberView(
                  membership.id().toString(),
                  membership.userId().toString(),
                  user == null ? "unknown user" : user.displayName(),
                  user == null ? "" : user.email(),
                  membership.roleId().toString(),
                  Optional.ofNullable(roleById.get(membership.roleId()))
                      .map(Tenancy.Role::name)
                      .orElse("—"),
                  orgWide,
                  user == null ? "unknown" : user.status().name().toLowerCase(),
                  !orgWide && !self && !outranked,
                  orgWide
                      // Names where, now that there is a where. It used to say "change it on
                      // the Access screen" on the Access screen, which is the shape of message
                      // that teaches people the app does not know what it is talking about.
                      ? "Organisation-wide access — change it in the organisation table below"
                      : self
                          ? "You cannot change your own access"
                          : outranked
                              ? user.displayName()
                                  + " holds permissions on this project that you do not"
                              : "");
            })
        .sorted(Comparator.comparing(Views.MemberView::displayName))
        .toList();
  }

  /**
   * Invitations the reader may see. An organisation administrator sees every one; anybody else
   * sees only the open project's. A project admin was being shown who had been invited to other
   * projects, and to every project, which is not theirs to know.
   */
  private List<Views.InvitationView> invitationViews(
      Actor actor,
      AccessData access,
      Tenancy.Tenant tenant,
      UUID openProjectId,
      List<Projects.Project> projects) {

    Map<UUID, Tenancy.Role> roleById = new HashMap<>();
    access.roles().forEach(role -> roleById.put(role.id(), role));
    boolean seesAll =
        organisationPermissions(actor, access).contains(PermissionKey.ADMIN_USERS_MANAGE.wire());

    return access.invitations().stream()
        .filter(invitation -> seesAll || openProjectId.equals(invitation.projectId()))
        .sorted(Comparator.comparing(Tenancy.Invitation::invitedAt).reversed())
        .map(
            invitation ->
                new Views.InvitationView(
                    invitation.id().toString(),
                    invitation.email(),
                    invitation.displayName(),
                    Optional.ofNullable(roleById.get(invitation.roleId()))
                        .map(Tenancy.Role::name)
                        .orElse("—"),
                    projectName(invitation.projectId(), tenant, projects),
                    invitation.acceptedAt() != null
                        ? "Accepted, " + SHORT_DATE.format(invitation.acceptedAt())
                        : "Invited, "
                            + SHORT_DATE.format(invitation.invitedAt())
                            + " — not accepted"))
        .toList();
  }

  private static String projectName(
      UUID projectId, Tenancy.Tenant tenant, List<Projects.Project> projects) {
    if (projectId == null) {
      return tenant.name() + " — all projects";
    }
    return projects.stream()
        .filter(project -> project.id().equals(projectId))
        .map(Projects.Project::key)
        .findFirst()
        .orElse("unknown project");
  }


  // ---------------------------------------------------------------------------
  // Steps
  // ---------------------------------------------------------------------------

  /**
   * Everything about the reader that a step needs, worked out once.
   *
   * @param roleIds the roles this person holds that apply to this project — their
   *     organisation-wide memberships plus their membership of this project. Matched by id, not
   *     by key: a step names a role by id, and two roles in one organisation may share a name.
   * @param roleNamesById for the "only QA may tick this" wording.
   * @param mayOverride whether this person can tick past the role gate. Same permission that
   *     builds the checklist, and every use of it is recorded as an override.
   */
  private record StepContext(
      UUID userId,
      Set<UUID> roleIds,
      Map<UUID, String> roleNamesById,
      boolean mayOverride,
      boolean manager,
      boolean updatesDeliverables) {}

  private static StepContext stepContext(Actor actor, AccessData access) {
    Set<UUID> roleIds =
        access.memberships().stream()
            .filter(membership -> membership.userId().equals(actor.userId()))
            .filter(
                membership ->
                    membership.projectId() == null
                        || membership.projectId().equals(actor.projectId()))
            .map(Tenancy.Membership::roleId)
            .collect(java.util.stream.Collectors.toSet());

    Map<UUID, String> names = new LinkedHashMap<>();
    access.roles().forEach(role -> names.put(role.id(), role.name()));

    return new StepContext(
        actor.userId(),
        roleIds,
        names,
        actor.can(PermissionKey.PROJECT_CONFIG),
        actor.can(PermissionKey.ASSIGNMENT_MANAGE),
        actor.can(PermissionKey.DELIVERABLE_UPDATE));
  }

  /**
   * The library, with each step's live usage count.
   *
   * <p>Counted over the entries rather than stored on the definition: a count maintained by hand
   * is a count that is eventually wrong, and there are tens of these rows, not millions.
   */
  private List<StepViews.StepDefinitionView> stepLibraryViews(
      ProjectData data, StepContext context) {

    return data.steps().activeDefinitions().stream()
        .map(
            definition ->
                new StepViews.StepDefinitionView(
                    definition.id().toString(),
                    definition.name(),
                    definition.description(),
                    definition.roleIds().stream().map(UUID::toString).sorted().toList(),
                    roleNames(context, definition),
                    (int)
                        data.steps().entries().stream()
                            .filter(entry -> entry.definitionId().equals(definition.id()))
                            .count()))
        .toList();
  }

  /** The checklists attached to one thing, each with its entries, history and comments. */
  private List<StepViews.StepListView> stepListViews(
      ProjectData data, StepContext context, Scope scopeType, UUID scopeId) {

    return data.steps().resolve(scopeType, scopeId).stream()
        .map(
            resolved -> {
              List<StepViews.StepEntryView> entries =
                  resolved.entries().stream()
                      .map(entry -> stepEntryView(data, context, resolved, entry))
                      .toList();

              return new StepViews.StepListView(
                  resolved.list().id().toString(),
                  resolved.list().name(),
                  resolved.list().enforceOrder(),
                  resolved.readiness(),
                  (int)
                      entries.stream()
                          .filter(entry -> Steps.State.DONE.wire().equals(entry.state()))
                          .count(),
                  (int)
                      entries.stream()
                          .filter(entry -> Steps.State.BLOCKED.wire().equals(entry.state()))
                          .count(),
                  entries);
            })
        .toList();
  }

  /**
   * One step, with the answer to "can I tick this" already worked out.
   *
   * <p>Order first, then role — the same order {@code StepUseCases} checks them in, and for the
   * same reason: "step 1 is not done yet" is the useful answer, and reporting a permission
   * problem instead would send somebody to ask an administrator about the wrong thing.
   */
  private StepViews.StepEntryView stepEntryView(
      ProjectData data, StepContext context, Steps.ResolvedList list, Steps.ResolvedEntry entry) {

    List<String> allowedRoles = roleNames(context, entry.definition());
    boolean allowedByRole = StepGate.mayTick(context.roleIds(), entry.definition());
    Optional<String> orderBlocker = StepGate.orderBlocker(list, entry.entry().id());

    boolean canTick;
    String lockedReason;
    if (orderBlocker.isPresent()) {
      canTick = false;
      lockedReason =
          list.list().name() + " runs in order, and " + quote(orderBlocker.get()) + " is not done yet.";
    } else if (allowedByRole) {
      canTick = true;
      lockedReason = "";
    } else if (context.mayOverride()) {
      // Offered, but never silently: the screen warns first, because the record will name them
      // as having ticked on somebody else's behalf.
      canTick = true;
      lockedReason =
          allowedRoles.isEmpty()
              ? "This step names no role that still exists. Ticking it will be recorded as an override."
              : "Reserved for "
                  + String.join(" or ", allowedRoles)
                  + ". Ticking it will be recorded as your override on their behalf.";
    } else {
      canTick = false;
      lockedReason = StepGate.deniedReason(entry.definition(), allowedRoles);
    }

    return new StepViews.StepEntryView(
        entry.entry().id().toString(),
        entry.definition().id().toString(),
        entry.definition().name(),
        entry.definition().description(),
        entry.progress().state().wire(),
        entry.progress().blockedReason(),
        changedByName(data, entry.progress().changedBy()),
        iso(entry.progress().changedAt()),
        allowedRoles,
        canTick,
        canTick && !allowedByRole,
        lockedReason,
        // The last few. The full history is in the events table and is never truncated there.
        data.steps().eventsOf(entry.entry().id()).stream()
            .limit(8)
            .map(
                event ->
                    new StepViews.StepEventView(
                        event.id().toString(),
                        event.from().wire(),
                        event.to().wire(),
                        StepGate.describe(event.from(), event.to()),
                        event.isOverride(),
                        event.reason(),
                        event.byName(),
                        iso(event.at())))
            .toList(),
        data.steps().commentsOf(entry.entry().id()).stream()
            .map(
                comment ->
                    new StepViews.StepCommentView(
                        comment.id().toString(),
                        comment.authorName(),
                        comment.body(),
                        iso(comment.createdAt()),
                        context.userId().equals(comment.authorId())))
            .toList());
  }

  private static String quote(String value) {
    return '"' + value + '"';
  }

  private static List<String> roleNames(StepContext context, Steps.Definition definition) {
    return definition.roleIds().stream()
        .map(context.roleNamesById()::get)
        .filter(java.util.Objects::nonNull)
        .sorted()
        .toList();
  }

  /**
   * Who last moved a step, by name.
   *
   * <p>{@code step_records} keeps only the user id. The events for the same entry already carry
   * the name, so this reads it back from there rather than adding a join — and a user who has
   * since been removed reads as a removed account rather than as a bare uuid.
   */
  private static String changedByName(ProjectData data, UUID userId) {
    if (userId == null) {
      return null;
    }
    return data.steps().events().stream()
        .filter(event -> userId.equals(event.byUserId()))
        .map(Steps.Event::byName)
        .findFirst()
        .orElse("a removed account");
  }

  // ---------------------------------------------------------------------------
  // Drift
  // ---------------------------------------------------------------------------

  private DriftViews.DriftView driftView(
      ProjectData data,
      List<Projects.DeliverableColumn> columns,
      List<Views.SubModuleView> subModules,
      Instant now) {

    List<DriftAnalysis.Resolved> resolved =
        DriftAnalysis.resolve(data.driftDeliverables(), data.driftObservations(), columns);

    List<DriftViews.DriftRowView> rows = DriftAnalysis.rows(data.project().id(), resolved);

    // The latest report per environment, so "when did anyone last look" is answerable. An
    // environment with no report at all still gets a row: the absence is the answer.
    List<DriftViews.DriftReportView> reports = new ArrayList<>();
    for (Drift.Environment environment : Drift.ENVIRONMENTS) {
      Optional<Drift.Report> latest =
          data.driftReports().stream()
              .filter(report -> report.environment() == environment)
              .max(Comparator.comparing(Drift.Report::at));

      reports.add(
          latest
              .map(
                  report ->
                      new DriftViews.DriftReportView(
                          environment.wire(),
                          report.agent(),
                          iso(report.at()),
                          report.observationCount()))
              .orElseGet(
                  () -> new DriftViews.DriftReportView(environment.wire(), "no agent", "", 0)));
    }

    List<DriftViews.DriftPromotionView> promotions =
        data.driftPromotions().stream()
            .sorted(Comparator.comparing(Drift.Promotion::at).reversed())
            .limit(5)
            .map(
                promotion ->
                    new DriftViews.DriftPromotionView(
                        promotion.id().toString(),
                        promotion.fromEnvironment().wire(),
                        promotion.toEnvironment().wire(),
                        promotion.promotedBy(),
                        iso(promotion.at()),
                        iso(promotion.confirmedAt()),
                        promotion.hashes().size()))
            .toList();

    return new DriftViews.DriftView(
        rows,
        DriftAnalysis.warnings(resolved, data.driftReports(), subModules, now),
        PromotionGate.evaluate(columns, subModules, rows),
        reports,
        promotions);
  }

  /** ISO-8601 with an offset, matching what the TypeScript service emits. Null stays null. */
  private static String iso(Instant instant) {
    return instant == null ? null : instant.toString();
  }

  @SuppressWarnings("unused")
  private static String iso(LocalDate date) {
    return date == null ? null : date.toString();
  }
}
