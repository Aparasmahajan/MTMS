package io.mtms.application.usecase;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.OwnerRepository;
import io.mtms.application.port.ProjectRepository;
import io.mtms.application.port.StepRepository;
import io.mtms.application.port.SubModuleRepository;
import io.mtms.application.port.WorkRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Work;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The daily work log, leave and holidays, and the project's rules for both.
 *
 * <p>Who may do what:
 *
 * <ul>
 *   <li><strong>Logging work</strong> — anyone assigned to the sub-module (on it, on one of its
 *       sub-activities, or on its module), and anyone who can assign people. Entries are always
 *       the author's own; nobody logs a day on somebody else's behalf.
 *   <li><strong>Changing or removing an entry</strong> — its author, while it is inside the
 *       project's edit window. After that it is a record. People who assign work may remove one
 *       at any time (a duplicate, a wrong sub-module) but never rewrite it.
 *   <li><strong>Leave</strong> — your own, if the project allows it; anybody's, and holidays,
 *       with {@code assignment.manage}.
 *   <li><strong>Settings and leave types</strong> — {@code assignment.manage}.
 * </ul>
 *
 * <p>Log entries are not written to the audit feed: they are a record in their own right, with
 * their author and time on them, and a dozen a day per person would bury every other change.
 * Leave and settings are, because who changed the rules is the question asked later.
 */
@Service
public class WorkUseCases {

  private static final int MAX_TEXT = 1000;
  private static final int MAX_LEAVE_DAYS = 366;

  private final WorkRepository work;
  private final SubModuleRepository subModules;
  private final OwnerRepository owners;
  private final ProjectRepository projects;
  private final StepRepository steps;
  private final AccessRepository access;
  private final MutationSupport support;
  private final Clock clock;

  @Autowired
  public WorkUseCases(
      WorkRepository work,
      SubModuleRepository subModules,
      OwnerRepository owners,
      ProjectRepository projects,
      StepRepository steps,
      AccessRepository access,
      MutationSupport support) {
    this(work, subModules, owners, projects, steps, access, support, Clock.systemDefaultZone());
  }

  /** With a fixed clock, for tests that need "today" to be a particular day. */
  public WorkUseCases(
      WorkRepository work,
      SubModuleRepository subModules,
      OwnerRepository owners,
      ProjectRepository projects,
      StepRepository steps,
      AccessRepository access,
      MutationSupport support,
      Clock clock) {
    this.work = work;
    this.subModules = subModules;
    this.owners = owners;
    this.projects = projects;
    this.steps = steps;
    this.access = access;
    this.support = support;
    this.clock = clock;
  }

  /**
   * One day's work, as sent.
   *
   * @param subActivityId optional; must belong to the sub-module.
   * @param stepEntryId optional; a checklist step in this project.
   * @param hours optional unless the project requires it.
   */
  public record LogEntry(
      UUID subModuleId,
      UUID subActivityId,
      UUID stepEntryId,
      LocalDate workDate,
      BigDecimal hours,
      String summary,
      String blocker) {}

  /**
   * @param userId whose leave. Ignored for a holiday.
   * @param holiday the whole project is off; needs {@code assignment.manage}.
   */
  public record LeaveRequest(
      UUID userId,
      boolean holiday,
      LocalDate startDate,
      LocalDate endDate,
      String type,
      boolean halfDay,
      String note) {}

  public record SettingsRequest(
      boolean hoursRequired,
      BigDecimal maxHoursPerDay,
      int editWindowDays,
      int quietAfterDays,
      Set<DayOfWeek> workingDays,
      boolean selfLeave,
      List<String> leaveTypes) {}

  // --- Log -------------------------------------------------------------------

  @Transactional
  public UUID log(Actor actor, LogEntry entry) {
    UUID projectId = actor.projectId();
    Work.Settings settings = work.settings(projectId);
    LocalDate today = LocalDate.now(clock);

    Modules.SubModule subModule = subModuleOf(projectId, entry.subModuleId());
    requireMayLog(actor, subModule);
    validateEntry(projectId, subModule, entry, settings, today);
    requireWithinDailyLimit(actor, settings, entry.workDate(), entry.hours(), null);

    Instant now = clock.instant();
    UUID id = UUID.randomUUID();
    work.insertLog(
        new Work.Log(
            id,
            projectId,
            actor.userId(),
            subModule.id(),
            entry.subActivityId(),
            entry.stepEntryId(),
            entry.workDate(),
            hours(entry.hours()),
            entry.summary().trim(),
            blank(entry.blocker()),
            now,
            null));

    startAssignments(actor, subModule, entry.subActivityId(), now);
    support.bump(projectId);
    return id;
  }

  @Transactional
  public void updateLog(Actor actor, UUID logId, LogEntry entry) {
    UUID projectId = actor.projectId();
    Work.Settings settings = work.settings(projectId);
    LocalDate today = LocalDate.now(clock);

    Work.Log existing =
        work.findLog(projectId, logId)
            .orElseThrow(() -> ServiceException.notFound("That work log entry no longer exists."));
    if (!existing.userId().equals(actor.userId())) {
      throw ServiceException.forbidden("Only the person who wrote an entry can change it.");
    }
    requireEditable(existing, settings, today);

    // Moving it to another sub-module is checked as if it were logged there.
    UUID target = entry.subModuleId() == null ? existing.subModuleId() : entry.subModuleId();
    Modules.SubModule subModule = subModuleOf(projectId, target);
    if (!target.equals(existing.subModuleId())) {
      requireMayLog(actor, subModule);
    }
    LogEntry merged =
        new LogEntry(
            target,
            entry.subActivityId(),
            entry.stepEntryId(),
            entry.workDate() == null ? existing.workDate() : entry.workDate(),
            entry.hours(),
            entry.summary(),
            entry.blocker());
    validateEntry(projectId, subModule, merged, settings, today);
    requireWithinDailyLimit(actor, settings, merged.workDate(), merged.hours(), existing.id());

    work.updateLog(
        existing.edited(
            subModule.id(),
            merged.subActivityId(),
            merged.stepEntryId(),
            merged.workDate(),
            hours(merged.hours()),
            merged.summary().trim(),
            blank(merged.blocker()),
            clock.instant()));
    support.bump(projectId);
  }

  @Transactional
  public void deleteLog(Actor actor, UUID logId) {
    UUID projectId = actor.projectId();
    Work.Log existing =
        work.findLog(projectId, logId)
            .orElseThrow(() -> ServiceException.notFound("That work log entry no longer exists."));

    boolean manager = actor.can(PermissionKey.ASSIGNMENT_MANAGE);
    if (!manager) {
      if (!existing.userId().equals(actor.userId())) {
        throw ServiceException.forbidden("Only the person who wrote an entry can remove it.");
      }
      requireEditable(existing, work.settings(projectId), LocalDate.now(clock));
    }

    work.deleteLog(logId);
    if (!existing.userId().equals(actor.userId())) {
      support.record(
          actor, projectId, io.mtms.domain.model.Audit.Scope.MODULE, "WORK LOG",
          "removed an entry for " + existing.workDate(), existing.subModuleId(), null);
    }
    support.bump(projectId);
  }

  // --- Leave -----------------------------------------------------------------

  @Transactional
  public UUID recordLeave(Actor actor, LeaveRequest request) {
    UUID projectId = actor.projectId();
    Work.Settings settings = work.settings(projectId);
    boolean manager = actor.can(PermissionKey.ASSIGNMENT_MANAGE);

    UUID userId = request.holiday() ? null : request.userId() == null ? actor.userId() : request.userId();
    if (userId == null && !manager) {
      throw ServiceException.forbidden(
          "Only somebody who can assign people may add a holiday for the whole project.");
    }
    if (userId != null && !userId.equals(actor.userId()) && !manager) {
      throw ServiceException.forbidden(
          "You can record your own leave. Somebody who can assign people records it for others.");
    }
    if (userId != null && userId.equals(actor.userId()) && !manager && !settings.selfLeave()) {
      throw ServiceException.forbidden(
          "In this project leave is recorded by whoever assigns the work. Ask them to add it.");
    }

    Tenancy.User person = null;
    if (userId != null) {
      person =
          access.findUser(actor.tenantId(), userId)
              .orElseThrow(() -> ServiceException.notFound("That person is not in this organisation."));
    }

    if (request.startDate() == null) {
      throw ServiceException.validation("Leave needs a start date.");
    }
    LocalDate end = request.endDate() == null ? request.startDate() : request.endDate();
    if (end.isBefore(request.startDate())) {
      throw ServiceException.validation("Leave cannot end before it starts.");
    }
    if (ChronoUnit.DAYS.between(request.startDate(), end) >= MAX_LEAVE_DAYS) {
      throw ServiceException.validation("One entry can cover at most a year. Split it.");
    }
    if (request.halfDay() && !end.equals(request.startDate())) {
      throw ServiceException.validation("A half day is a single day.");
    }
    String type = request.type() == null ? "" : request.type().trim();
    if (!settings.leaveTypes().contains(type)) {
      throw ServiceException.validation(
          "Choose one of this project's leave types: " + String.join(", ", settings.leaveTypes()) + ".");
    }
    String note = request.note() == null ? "" : request.note().trim();
    if (note.length() > 300) {
      throw ServiceException.validation("Keep the note under 300 characters.");
    }
    if (userId != null
        && !work.leaveOverlapping(projectId, userId, request.startDate(), end).isEmpty()) {
      throw ServiceException.conflict(
          person.displayName() + " already has leave on some of those days. Remove that first.");
    }

    UUID id = UUID.randomUUID();
    work.insertLeave(
        new Work.Leave(
            id, projectId, userId, request.startDate(), end, type, request.halfDay(), note,
            actor.who(), clock.instant()));

    String whose = userId == null ? "holiday" : person.displayName();
    support.recordProjectChange(
        actor, projectId, "LEAVE",
        whose + " — " + type + " " + range(request.startDate(), end) + (request.halfDay() ? " (half day)" : ""));
    support.bump(projectId);
    return id;
  }

  @Transactional
  public void removeLeave(Actor actor, UUID leaveId) {
    UUID projectId = actor.projectId();
    Work.Leave leave =
        work.findLeave(projectId, leaveId)
            .orElseThrow(() -> ServiceException.notFound("That leave entry no longer exists."));

    boolean manager = actor.can(PermissionKey.ASSIGNMENT_MANAGE);
    boolean own = actor.userId().equals(leave.userId());
    if (!manager && !(own && work.settings(projectId).selfLeave())) {
      throw ServiceException.forbidden(
          leave.isHoliday()
              ? "Only somebody who can assign people may remove a holiday."
              : "Only the person on leave, or somebody who can assign people, may remove it.");
    }

    work.deleteLeave(leaveId);
    support.recordProjectChange(
        actor, projectId, "LEAVE",
        "removed " + leave.type() + " " + range(leave.startDate(), leave.endDate()));
    support.bump(projectId);
  }

  // --- Settings --------------------------------------------------------------

  @Transactional
  public void updateSettings(Actor actor, SettingsRequest request) {
    actor.require(PermissionKey.ASSIGNMENT_MANAGE);
    UUID projectId = actor.projectId();

    BigDecimal max = request.maxHoursPerDay();
    if (max == null || max.signum() <= 0 || max.compareTo(BigDecimal.valueOf(24)) > 0) {
      throw ServiceException.validation("The daily limit is between 0 and 24 hours.");
    }
    if (request.editWindowDays() < 0 || request.editWindowDays() > 90) {
      throw ServiceException.validation("Entries can stay editable for 0 to 90 days.");
    }
    if (request.quietAfterDays() < 1 || request.quietAfterDays() > 30) {
      throw ServiceException.validation("Quiet is flagged after 1 to 30 working days.");
    }
    if (request.workingDays() == null || request.workingDays().isEmpty()) {
      throw ServiceException.validation("Pick at least one working day.");
    }
    Set<String> types = new LinkedHashSet<>();
    for (String type : request.leaveTypes() == null ? List.<String>of() : request.leaveTypes()) {
      String trimmed = type == null ? "" : type.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      if (trimmed.length() > 40) {
        throw ServiceException.validation("A leave type is at most 40 characters.");
      }
      types.add(trimmed);
    }
    if (types.isEmpty()) {
      throw ServiceException.validation("Keep at least one leave type.");
    }
    if (types.size() > 20) {
      throw ServiceException.validation("At most 20 leave types.");
    }

    work.saveSettings(
        new Work.Settings(
            projectId,
            request.hoursRequired(),
            max.setScale(2, RoundingMode.HALF_UP),
            request.editWindowDays(),
            request.quietAfterDays(),
            request.workingDays(),
            request.selfLeave(),
            new ArrayList<>(types)),
        actor.who(),
        clock.instant());
    support.recordProjectChange(actor, projectId, "CONFIG", "work log and leave settings changed");
    support.bump(projectId);
  }

  // --- Rules -----------------------------------------------------------------

  private Modules.SubModule subModuleOf(UUID projectId, UUID subModuleId) {
    if (subModuleId == null) {
      throw ServiceException.validation("Say which sub-module the work was on.");
    }
    return subModules
        .find(projectId, subModuleId)
        .orElseThrow(() -> ServiceException.notFound("That sub-module is not in this project."));
  }

  /** Assigned on the sub-module, one of its sub-activities or its module — or a manager. */
  private void requireMayLog(Actor actor, Modules.SubModule subModule) {
    if (actor.can(PermissionKey.ASSIGNMENT_MANAGE) || isAssigned(actor.userId(), subModule)) {
      return;
    }
    throw ServiceException.forbidden(
        "Only people assigned to " + subModule.label() + " can log work on it. Ask whoever"
            + " assigns work to add you.");
  }

  private boolean isAssigned(UUID userId, Modules.SubModule subModule) {
    Set<UUID> subActivityIds = new java.util.HashSet<>();
    subModules.subActivities(subModule.id()).forEach(sub -> subActivityIds.add(sub.id()));
    UUID moduleId =
        projects.config(subModule.projectId()).moduleNamed(subModule.moduleName())
            .map(Modules.Module::id)
            .orElse(null);
    return owners.load(subModule.projectId()).stream()
        .filter(owner -> owner.userId().equals(userId))
        .anyMatch(
            owner ->
                (owner.scopeType() == Scope.SUB_MODULE && owner.scopeId().equals(subModule.id()))
                    || (owner.scopeType() == Scope.SUB_ACTIVITY
                        && subActivityIds.contains(owner.scopeId()))
                    || (owner.scopeType() == Scope.MODULE && owner.scopeId().equals(moduleId)));
  }

  private void validateEntry(
      UUID projectId,
      Modules.SubModule subModule,
      LogEntry entry,
      Work.Settings settings,
      LocalDate today) {

    if (entry.workDate() == null) {
      throw ServiceException.validation("Say which day the work was done.");
    }
    if (entry.workDate().isAfter(today)) {
      throw ServiceException.validation("Work can only be logged for today or earlier.");
    }
    if (entry.workDate().isBefore(today.minusDays(settings.editWindowDays()))) {
      throw ServiceException.validation(
          "This project accepts entries up to " + settings.editWindowDays()
              + " days back. Ask whoever assigns work if a day is missing.");
    }
    if (entry.summary() == null || entry.summary().isBlank()) {
      throw ServiceException.validation("Say what was done.");
    }
    if (entry.summary().length() > MAX_TEXT
        || (entry.blocker() != null && entry.blocker().length() > MAX_TEXT)) {
      throw ServiceException.validation("Keep each field under " + MAX_TEXT + " characters.");
    }
    if (entry.hours() == null) {
      if (settings.hoursRequired()) {
        throw ServiceException.validation("This project asks for hours on every entry.");
      }
    } else if (entry.hours().signum() <= 0 || entry.hours().compareTo(settings.maxHoursPerDay()) > 0) {
      throw ServiceException.validation(
          "Hours are more than 0 and at most " + settings.maxHoursPerDay().stripTrailingZeros().toPlainString()
              + " in this project.");
    }
    // Work on a sub-module that is split into sub-activities is always on one of them: "the
    // whole thing" says nothing about where the time went.
    if (entry.subActivityId() == null && !subModules.subActivities(subModule.id()).isEmpty()) {
      throw ServiceException.validation(
          "Choose which sub-activity of " + subModule.label() + " this work was on.");
    }
    if (entry.subActivityId() != null
        && subModules.subActivity(subModule.id(), entry.subActivityId()).isEmpty()) {
      throw ServiceException.validation("That sub-activity is not part of " + subModule.label() + ".");
    }
    if (entry.stepEntryId() != null
        && steps.load(projectId).entries().stream()
            .noneMatch(step -> step.id().equals(entry.stepEntryId()))) {
      throw ServiceException.validation("That checklist step is not in this project.");
    }
  }

  private void requireWithinDailyLimit(
      Actor actor, Work.Settings settings, LocalDate date, BigDecimal hours, UUID excluding) {
    if (hours == null) {
      return;
    }
    BigDecimal total =
        work.logsOn(actor.projectId(), actor.userId(), date).stream()
            .filter(log -> !log.id().equals(excluding))
            .map(Work.Log::hours)
            .filter(Objects::nonNull)
            .reduce(BigDecimal.ZERO, BigDecimal::add)
            .add(hours);
    if (total.compareTo(settings.maxHoursPerDay()) > 0) {
      throw ServiceException.validation(
          "That makes " + total.stripTrailingZeros().toPlainString() + " hours on " + date
              + ", over this project's limit of "
              + settings.maxHoursPerDay().stripTrailingZeros().toPlainString() + ".");
    }
  }

  private static void requireEditable(Work.Log log, Work.Settings settings, LocalDate today) {
    if (!log.isEditable(today, settings.editWindowDays())) {
      throw ServiceException.forbidden(
          "Entries can be changed for " + settings.editWindowDays()
              + " days. This one is a record now.");
    }
  }

  /**
   * Logging work on something you were assigned and had not started starts it.
   *
   * <p>So the actual start date on the schedule is the day work was first logged, without
   * anybody having to remember to move a status first.
   */
  private void startAssignments(
      Actor actor, Modules.SubModule subModule, UUID subActivityId, Instant at) {
    for (Owners.Owner owner : owners.load(subModule.projectId())) {
      boolean mine = owner.userId().equals(actor.userId());
      boolean here =
          (owner.scopeType() == Scope.SUB_MODULE && owner.scopeId().equals(subModule.id()))
              || (subActivityId != null
                  && owner.scopeType() == Scope.SUB_ACTIVITY
                  && owner.scopeId().equals(subActivityId));
      if (mine && here && owner.status() == Owners.Status.NOT_STARTED) {
        owners.update(owner.withStatus(Owners.Status.ACTIVE, at));
      }
    }
  }

  private static BigDecimal hours(BigDecimal value) {
    return value == null ? null : value.setScale(2, RoundingMode.HALF_UP);
  }

  private static String blank(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private static String range(LocalDate start, LocalDate end) {
    return start.equals(end) ? start.toString() : start + " to " + end;
  }
}
