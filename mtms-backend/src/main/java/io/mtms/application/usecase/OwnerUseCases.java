package io.mtms.application.usecase;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.OwnerRepository;
import io.mtms.application.port.ProjectRepository;
import io.mtms.application.port.SubModuleRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Assignments: who works on what, for which team, by when.
 *
 * <p>One overall owner plus any number of people per team, at any of the three levels. Two
 * developers on the same sub-module are two rows, each with their own dates and status.
 *
 * <p>The teams are the project's roles. There is deliberately no second list of "teams" to keep
 * in step with the roles — an admin who hides the QA role has removed the QA row from every
 * picker in the same action.
 *
 * <p><strong>An assignee is an account, not a name.</strong> Everything here refuses a user who
 * is not in this organisation, because nothing can ever be sent to a name.
 *
 * <p>Who may do what: {@code assignment.manage} assigns, removes and sets dates. The assignee may
 * move their own status (not started, active, done) without it — reporting your own progress
 * should not need a manager.
 */
@Service
public class OwnerUseCases {

  private final OwnerRepository owners;
  private final SubModuleRepository subModules;
  private final ProjectRepository projects;
  private final AccessRepository access;
  private final NotificationUseCases notifications;
  private final MutationSupport support;

  public OwnerUseCases(
      OwnerRepository owners,
      SubModuleRepository subModules,
      ProjectRepository projects,
      AccessRepository access,
      NotificationUseCases notifications,
      MutationSupport support) {
    this.owners = owners;
    this.subModules = subModules;
    this.projects = projects;
    this.access = access;
    this.notifications = notifications;
    this.support = support;
  }

  /** What an assignment is created with. Dates are optional; cascade applies to modules only. */
  public record Assignment(
      Scope scopeType,
      UUID scopeId,
      UUID roleId,
      UUID userId,
      LocalDate plannedStart,
      LocalDate dueDate,
      boolean cascade) {}

  /** The assignment with no dates and no cascade — what an owner used to be. */
  @Transactional
  public UUID assign(Actor actor, Scope scopeType, UUID scopeId, UUID roleId, UUID userId) {
    return assign(actor, new Assignment(scopeType, scopeId, roleId, userId, null, null, false));
  }

  /**
   * Assigns somebody.
   *
   * <p>With {@code cascade} on a module, the person is also assigned to every sub-module on it
   * (skipping any that already have them for that team), and to sub-modules created later — see
   * {@link #copyModuleAssignments}.
   */
  @Transactional
  public UUID assign(Actor actor, Assignment request) {
    actor.require(PermissionKey.ASSIGNMENT_MANAGE);
    UUID projectId = actor.projectId();

    Tenancy.User user =
        access
            .findUser(actor.tenantId(), request.userId())
            .orElseThrow(
                () -> ServiceException.notFound("That person is not in this organisation."));

    if (user.status() == Tenancy.UserStatus.DEACTIVATED) {
      throw ServiceException.validation(
          user.displayName() + " is deactivated. A deactivated account cannot be assigned.");
    }

    String team = teamName(actor, request.roleId());
    requireDateOrder(request.plannedStart(), request.dueDate());
    String what = requireScope(projectId, request.scopeType(), request.scopeId());

    if (request.cascade() && request.scopeType() != Scope.MODULE) {
      throw ServiceException.validation(
          "Only a module assignment can apply to its sub-modules.");
    }

    Owners.Owner owner =
        new Owners.Owner(
            UUID.randomUUID(), projectId, request.scopeType(), request.scopeId(),
            request.roleId(), request.userId(), Instant.now(),
            request.plannedStart(), request.dueDate(), Owners.Status.NOT_STARTED,
            null, null, request.cascade());
    owners.insert(owner);

    int copied = 0;
    if (request.cascade()) {
      String moduleName = moduleName(projectId, request.scopeId());
      for (Modules.SubModule subModule : subModules.findAll(projectId)) {
        if (subModule.moduleName().equals(moduleName)
            && copyIfAbsent(owner, Scope.SUB_MODULE, subModule.id())) {
          copied++;
        }
      }
    }

    record(actor, projectId, request.scopeType(), request.scopeId(),
        "assigned — " + user.displayName() + " for " + team + " on " + what
            + dates(request.plannedStart(), request.dueDate())
            + (request.cascade()
                ? ", and on " + copied + (copied == 1 ? " sub-module" : " sub-modules") + " under it"
                : ""));

    notifications.notify(
        actor,
        Set.of(request.userId()),
        Notifications.Kind.ASSIGNED,
        "You were assigned to " + what,
        actor.who() + " assigned you for " + team
            + dates(request.plannedStart(), request.dueDate()) + ".",
        linkTo(projectId, request.scopeType(), request.scopeId()));

    support.bump(projectId);
    return owner.id();
  }

  /**
   * Changes an assignment's dates and status.
   *
   * <p>Each argument is optional: {@code null} leaves it as it is. Clearing a date is done with
   * {@code clearStart} / {@code clearDue}, because "no date" and "not mentioned" are different.
   */
  @Transactional
  public void update(
      Actor actor,
      UUID ownerId,
      LocalDate plannedStart,
      boolean clearStart,
      LocalDate dueDate,
      boolean clearDue,
      Owners.Status status) {

    UUID projectId = actor.projectId();
    Owners.Owner owner =
        owners
            .find(projectId, ownerId)
            .orElseThrow(() -> ServiceException.notFound("That assignment is not in this project."));

    boolean datesChange = plannedStart != null || clearStart || dueDate != null || clearDue;
    boolean mine = owner.userId().equals(actor.userId());

    if (datesChange) {
      actor.require(PermissionKey.ASSIGNMENT_MANAGE);
    }
    if (status != null && !mine && !actor.can(PermissionKey.ASSIGNMENT_MANAGE)) {
      throw ServiceException.forbidden(
          "Only the person assigned, or somebody who can assign people, may change its status.");
    }

    LocalDate nextStart = clearStart ? null : plannedStart != null ? plannedStart : owner.plannedStart();
    LocalDate nextDue = clearDue ? null : dueDate != null ? dueDate : owner.dueDate();
    requireDateOrder(nextStart, nextDue);

    Owners.Owner next = owner.withDates(nextStart, nextDue);
    if (status != null && status != owner.status()) {
      next = next.withStatus(status, Instant.now());
    }
    if (next.equals(owner)) {
      return;
    }
    owners.update(next);

    String who = displayName(actor, owner.userId());
    StringBuilder what = new StringBuilder("assignment changed — ").append(who);
    if (status != null && status != owner.status()) {
      what.append(": ").append(label(owner.status())).append(" → ").append(label(status));
    }
    if (datesChange) {
      what.append(dates(nextStart, nextDue).isEmpty() ? ", dates cleared" : dates(nextStart, nextDue));
    }
    record(actor, projectId, owner.scopeType(), owner.scopeId(), what.toString());
    support.bump(projectId);
  }

  @Transactional
  public void unassign(Actor actor, UUID ownerId) {
    actor.require(PermissionKey.ASSIGNMENT_MANAGE);
    UUID projectId = actor.projectId();

    Owners.Owner owner =
        owners
            .find(projectId, ownerId)
            .orElseThrow(() -> ServiceException.notFound("That assignment is not in this project."));

    owners.delete(ownerId);

    record(actor, projectId, owner.scopeType(), owner.scopeId(),
        "unassigned — " + displayName(actor, owner.userId()) + " from "
            + describe(projectId, owner.scopeType(), owner.scopeId()));
    support.bump(projectId);
  }

  /**
   * Gives a new sub-module the module's cascading assignments.
   *
   * <p>The companion to assigning with cascade: that covers the sub-modules that exist, this the
   * ones created next month, which would otherwise start with nobody on them. Silent, and part
   * of the creating request's transaction; zero copies is an ordinary answer.
   *
   * @return how many assignments were copied.
   */
  @Transactional
  public int copyModuleAssignments(Actor actor, UUID subModuleId, String moduleName) {
    UUID projectId = actor.projectId();
    Optional<Modules.Module> module =
        projects.config(projectId).moduleNamed(moduleName).filter(found -> !found.isArchived());
    if (module.isEmpty()) {
      return 0;
    }
    int copied = 0;
    for (Owners.Owner template : owners.findByScope(projectId, Scope.MODULE, module.get().id())) {
      if (template.cascadeDown() && copyIfAbsent(template, Scope.SUB_MODULE, subModuleId)) {
        copied++;
      }
    }
    return copied;
  }

  // ---------------------------------------------------------------------------

  private boolean copyIfAbsent(Owners.Owner template, Scope targetType, UUID targetId) {
    boolean already =
        owners.findByScope(template.projectId(), targetType, targetId).stream()
            .anyMatch(
                existing ->
                    Objects.equals(existing.roleId(), template.roleId())
                        && existing.userId().equals(template.userId()));
    if (already) {
      return false;
    }
    owners.insert(template.copyTo(targetType, targetId, Instant.now()));
    return true;
  }

  private String teamName(Actor actor, UUID roleId) {
    if (roleId == null) {
      return "Overall owner";
    }
    Tenancy.Role role =
        access
            .role(actor.tenantId(), roleId)
            .orElseThrow(() -> ServiceException.notFound("That team does not exist."));
    if (role.isHidden()) {
      throw ServiceException.validation(
          role.name()
              + " is hidden in this organisation, so nobody can be assigned for it. Show it"
              + " again on the Access screen first.");
    }
    return role.name();
  }

  private static void requireDateOrder(LocalDate start, LocalDate due) {
    if (start != null && due != null && due.isBefore(start)) {
      throw ServiceException.validation("The due date cannot be before the planned start.");
    }
  }

  /**
   * Checks that the thing exists in this project, and names it for the change feed.
   *
   * <p>Assigning to an id from another project, or to nothing, used to succeed and write a row no
   * screen would ever show.
   */
  private String requireScope(UUID projectId, Scope scopeType, UUID scopeId) {
    if (scopeId == null) {
      throw ServiceException.validation("Say what the person is being assigned to.");
    }
    return switch (scopeType) {
      case MODULE ->
          projects
              .config(projectId)
              .moduleById(scopeId)
              .map(Modules.Module::name)
              .orElseThrow(() -> ServiceException.notFound("That module is not in this project."));
      case SUB_MODULE ->
          subModules
              .find(projectId, scopeId)
              .map(Modules.SubModule::label)
              .orElseThrow(
                  () -> ServiceException.notFound("That sub-module is not in this project."));
      case SUB_ACTIVITY ->
          subActivityLabel(projectId, scopeId)
              .orElseThrow(
                  () -> ServiceException.notFound("That sub-activity is not in this project."));
    };
  }

  private String moduleName(UUID projectId, UUID moduleId) {
    return projects.config(projectId).moduleById(moduleId).map(Modules.Module::name).orElse("");
  }

  /**
   * What the thing is called, for the change feed.
   *
   * <p>A sub-module reads "CFX · 128_TGRP…" as it does everywhere else. A feed entry that said
   * "assigned on 9f3c-…" would be a row nobody can act on.
   */
  private String describe(UUID projectId, Scope scopeType, UUID scopeId) {
    return switch (scopeType) {
      case MODULE -> {
        String name = moduleName(projectId, scopeId);
        yield name.isEmpty() ? "a module" : name;
      }
      case SUB_MODULE ->
          subModules
              .find(projectId, scopeId)
              .map(Modules.SubModule::label)
              .orElse("a sub-module");
      case SUB_ACTIVITY -> subActivityLabel(projectId, scopeId).orElse("a sub-activity");
    };
  }

  private Optional<String> subActivityLabel(UUID projectId, UUID subActivityId) {
    return subModules.findAll(projectId).stream()
        .flatMap(
            subModule ->
                subModules.subActivities(subModule.id()).stream()
                    .filter(subActivity -> subActivity.id().equals(subActivityId))
                    .map(subActivity -> subModule.label() + " → " + subActivity.name()))
        .findFirst();
  }

  private String linkTo(UUID projectId, Scope scopeType, UUID scopeId) {
    return switch (scopeType) {
      case MODULE -> "/modules/" + scopeId;
      case SUB_MODULE -> "/sub-modules/" + scopeId;
      case SUB_ACTIVITY -> {
        UUID parent = parentOf(projectId, scopeType, scopeId);
        yield parent == null ? "/my-work" : "/sub-modules/" + parent;
      }
    };
  }

  private String displayName(Actor actor, UUID userId) {
    return access
        .findUser(actor.tenantId(), userId)
        .map(Tenancy.User::displayName)
        .orElse("a removed account");
  }

  private static String dates(LocalDate start, LocalDate due) {
    if (start == null && due == null) {
      return "";
    }
    if (start == null) {
      return ", due " + due;
    }
    if (due == null) {
      return ", starting " + start;
    }
    return ", " + start + " to " + due;
  }

  private static String label(Owners.Status status) {
    return switch (status) {
      case NOT_STARTED -> "not started";
      case ACTIVE -> "active";
      case DONE -> "done";
    };
  }

  /** Sub-module-scoped entries carry their sub-module, so the change shows on its own screen. */
  private void record(Actor actor, UUID projectId, Scope scopeType, UUID scopeId, String what) {
    support.record(
        actor,
        projectId,
        scopeType == Scope.MODULE ? Audit.Scope.PROJECT : Audit.Scope.MODULE,
        "TEAM",
        what,
        scopeType == Scope.SUB_MODULE ? scopeId : parentOf(projectId, scopeType, scopeId),
        scopeType == Scope.SUB_ACTIVITY ? scopeId : null);
  }

  private UUID parentOf(UUID projectId, Scope scopeType, UUID scopeId) {
    if (scopeType != Scope.SUB_ACTIVITY) {
      return null;
    }
    List<Modules.SubModule> all = subModules.findAll(projectId);
    return all.stream()
        .filter(
            subModule ->
                subModules.subActivities(subModule.id()).stream()
                    .anyMatch(subActivity -> subActivity.id().equals(scopeId)))
        .map(Modules.SubModule::id)
        .findFirst()
        .orElse(null);
  }
}
