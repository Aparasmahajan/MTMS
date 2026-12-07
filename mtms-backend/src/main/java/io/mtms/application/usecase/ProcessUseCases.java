package io.mtms.application.usecase;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.OwnerRepository;
import io.mtms.application.port.ProcessRepository;
import io.mtms.application.port.ProjectRepository;
import io.mtms.application.port.SubModuleRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Process;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The project's process stages, and where each sub-module stands on them.
 *
 * <p>Who may do what:
 *
 * <ul>
 *   <li><strong>Stages</strong> (add, rename, reorder, archive, choose the team that marks one) —
 *       {@code project.config}.
 *   <li><strong>Planned date</strong> — {@code assignment.manage}: it is a commitment, set by
 *       whoever hands out the work.
 *   <li><strong>Status, done date and note</strong> — whoever can assign people; otherwise, if the
 *       stage names a team, members of that team; otherwise anybody assigned to the sub-module or
 *       allowed to update deliverables.
 * </ul>
 */
@Service
public class ProcessUseCases {

  public static final int MAX_STAGES = 40;

  private final ProcessRepository process;
  private final SubModuleRepository subModules;
  private final OwnerRepository owners;
  private final ProjectRepository projects;
  private final AccessRepository access;
  private final MutationSupport support;
  private final Clock clock;

  @Autowired
  public ProcessUseCases(
      ProcessRepository process,
      SubModuleRepository subModules,
      OwnerRepository owners,
      ProjectRepository projects,
      AccessRepository access,
      MutationSupport support) {
    this(process, subModules, owners, projects, access, support, Clock.systemDefaultZone());
  }

  public ProcessUseCases(
      ProcessRepository process,
      SubModuleRepository subModules,
      OwnerRepository owners,
      ProjectRepository projects,
      AccessRepository access,
      MutationSupport support,
      Clock clock) {
    this.process = process;
    this.subModules = subModules;
    this.owners = owners;
    this.projects = projects;
    this.access = access;
    this.support = support;
    this.clock = clock;
  }

  /**
   * A change to one stage on one sub-module. Every field is optional; the date fields carry a
   * "present" flag so that sending null clears them while leaving them out keeps them.
   */
  public record ProgressChange(
      String status,
      LocalDate plannedDate,
      boolean plannedPresent,
      LocalDate doneDate,
      boolean donePresent,
      String note) {}

  // --- Stages ----------------------------------------------------------------

  @Transactional
  public UUID addStage(Actor actor, String name, String description, UUID roleId) {
    return addStage(actor, name, description, roleId, null, null);
  }

  /**
   * @param columnKeys the deliverable columns it follows; null or empty for marked by hand.
   * @param optionalKeys which of those are not required for the stage to be done.
   */
  @Transactional
  public UUID addStage(
      Actor actor,
      String name,
      String description,
      UUID roleId,
      List<String> columnKeys,
      List<String> optionalKeys) {
    actor.require(PermissionKey.PROJECT_CONFIG);
    UUID projectId = actor.projectId();
    List<Process.Stage> existing = process.stages(projectId);
    String clean = cleanName(name);
    requireUniqueName(existing, clean, null);
    requireRole(actor, roleId);
    if (existing.stream().filter(stage -> !stage.isArchived()).count() >= MAX_STAGES) {
      throw ServiceException.validation("A project can have at most " + MAX_STAGES + " stages.");
    }
    int order = existing.stream().mapToInt(Process.Stage::orderIndex).max().orElse(-1) + 1;
    List<String> keys = cleanColumnKeys(projectId, columnKeys);
    List<String> optional = cleanOptional(projectId, keys, optionalKeys);
    UUID id = UUID.randomUUID();
    process.insertStage(
        new Process.Stage(
            id, projectId, clean, cleanDescription(description), roleId, order, null,
            clock.instant(), keys, optional));
    support.recordProjectChange(
        actor, projectId, "PROCESS",
        "added stage “" + clean + "”"
            + (keys.isEmpty() ? "" : ", following " + followingLine(projectId, keys, optional)));
    support.bump(projectId);
    return id;
  }

  /**
   * @param archived null leaves it as it is; true hides the stage from every sub-module (its
   *     history is kept); false brings it back.
   */
  @Transactional
  public void updateStage(
      Actor actor,
      UUID stageId,
      String name,
      String description,
      UUID roleId,
      boolean rolePresent,
      Boolean archived) {
    updateStage(actor, stageId, name, description, roleId, rolePresent, archived, null, null);
  }

  /**
   * @param columnKeys null leaves what the stage follows as it is; empty makes it marked by hand;
   *     otherwise the deliverable columns it follows from now on.
   * @param optionalKeys null keeps the not-required ones that are still followed; otherwise which
   *     followed columns are not required.
   */
  @Transactional
  public void updateStage(
      Actor actor,
      UUID stageId,
      String name,
      String description,
      UUID roleId,
      boolean rolePresent,
      Boolean archived,
      List<String> columnKeys,
      List<String> optionalKeys) {
    actor.require(PermissionKey.PROJECT_CONFIG);
    UUID projectId = actor.projectId();
    Process.Stage stage = stageOf(projectId, stageId);
    List<Process.Stage> existing = process.stages(projectId);

    String nextName = name == null ? stage.name() : cleanName(name);
    requireUniqueName(existing, nextName, stage.id());
    String nextDescription = description == null ? stage.description() : cleanDescription(description);
    UUID nextRole = rolePresent ? roleId : stage.roleId();
    if (rolePresent) {
      requireRole(actor, roleId);
    }
    Process.Stage next = stage.edited(nextName, nextDescription, nextRole);
    List<String> what = new ArrayList<>();
    if (columnKeys != null || optionalKeys != null) {
      List<String> keys = columnKeys == null ? stage.columnKeys() : cleanColumnKeys(projectId, columnKeys);
      List<String> optional =
          optionalKeys == null
              ? stage.optionalKeys().stream().filter(keys::contains).toList()
              : cleanOptional(projectId, keys, optionalKeys);
      if (!keys.equals(stage.columnKeys()) || !optional.equals(stage.optionalKeys())) {
        next = next.following(keys, optional);
        what.add(
            keys.isEmpty()
                ? "“" + nextName + "” now marked by hand"
                : "“" + nextName + "” now follows " + followingLine(projectId, keys, optional));
      }
    }
    if (!nextName.equals(stage.name())) {
      what.add("renamed “" + stage.name() + "” to “" + nextName + "”");
    }
    if (!Objects.equals(nextRole, stage.roleId())) {
      what.add("“" + nextName + "” now marked by " + roleName(actor, nextRole));
    }
    if (archived != null && archived != stage.isArchived()) {
      if (archived) {
        next = next.archived(clock.instant());
        what.add("archived stage “" + nextName + "”");
      } else {
        int order = existing.stream().mapToInt(Process.Stage::orderIndex).max().orElse(-1) + 1;
        next = next.archived(null).at(order);
        what.add("restored stage “" + nextName + "”");
      }
    }
    if (next.equals(stage)) {
      return;
    }
    process.updateStage(next);
    support.recordProjectChange(
        actor, projectId, "PROCESS", what.isEmpty() ? "edited stage “" + nextName + "”" : String.join("; ", what));
    support.bump(projectId);
  }

  /** Puts the active stages in the order given. Every active stage must be named exactly once. */
  @Transactional
  public void reorder(Actor actor, List<UUID> order) {
    actor.require(PermissionKey.PROJECT_CONFIG);
    UUID projectId = actor.projectId();
    List<Process.Stage> active =
        process.stages(projectId).stream().filter(stage -> !stage.isArchived()).toList();
    Set<UUID> activeIds = active.stream().map(Process.Stage::id).collect(Collectors.toSet());
    if (order == null
        || order.size() != activeIds.size()
        || !new HashSet<>(order).equals(activeIds)) {
      throw ServiceException.validation("Send every active stage exactly once, in the new order.");
    }
    for (int i = 0; i < order.size(); i++) {
      UUID id = order.get(i);
      int index = i;
      active.stream()
          .filter(stage -> stage.id().equals(id))
          .findFirst()
          .filter(stage -> stage.orderIndex() != index)
          .ifPresent(stage -> process.updateStage(stage.at(index)));
    }
    support.recordProjectChange(actor, projectId, "PROCESS", "reordered stages");
    support.bump(projectId);
  }

  // --- Progress --------------------------------------------------------------

  @Transactional
  public void update(Actor actor, UUID subModuleId, UUID stageId, ProgressChange change) {
    UUID projectId = actor.projectId();
    Modules.SubModule subModule =
        subModules
            .find(projectId, subModuleId)
            .orElseThrow(() -> ServiceException.notFound("That sub-module is not in this project."));
    Process.Stage stage = stageOf(projectId, stageId);
    if (stage.isArchived()) {
      throw ServiceException.conflict("“" + stage.name() + "” has been archived. Ask an admin to restore it.");
    }
    if (subModule.isClosed()) {
      throw ServiceException.conflict(
          subModule.label() + " is signed off. Reopen it before changing its process.");
    }

    Process.Progress current =
        process
            .findProgress(subModuleId, stageId)
            .orElseGet(() -> Process.Progress.blank(projectId, subModuleId, stageId));
    LocalDate today = LocalDate.now(clock);

    boolean marking = change.status() != null || change.donePresent() || change.note() != null;
    if (change.plannedPresent()
        && !Objects.equals(change.plannedDate(), current.plannedDate())
        && !actor.can(PermissionKey.ASSIGNMENT_MANAGE)) {
      throw ServiceException.forbidden("Only somebody who can assign people may set planned dates.");
    }
    if (marking) {
      requireMayMark(actor, subModule, stage);
    }
    List<String> tracked = stage.trackedKeys(liveColumnKeys(projectId));
    if (!tracked.isEmpty()) {
      requireTrackedChange(stage, current, change, tracked, projectId);
    }

    Process.Status status = current.status();
    if (change.status() != null) {
      try {
        status = Process.Status.fromWire(change.status());
      } catch (IllegalArgumentException e) {
        throw ServiceException.validation("Status must be not_started, in_progress, done or skipped.");
      }
    }
    LocalDate planned = change.plannedPresent() ? change.plannedDate() : current.plannedDate();
    LocalDate done = change.donePresent() ? change.doneDate() : current.doneDate();
    String doneBy = current.doneBy();

    if (status == Process.Status.DONE) {
      if (done == null) {
        done = today;
      }
      if (current.status() != Process.Status.DONE || doneBy == null) {
        doneBy = actor.who();
      }
    } else if (change.donePresent() && change.doneDate() != null) {
      throw ServiceException.validation("A done date only goes on a stage marked done.");
    } else {
      done = null;
      doneBy = null;
    }
    if (done != null && done.isAfter(today)) {
      throw ServiceException.validation("The done date cannot be in the future.");
    }
    String note = change.note() == null ? current.note() : change.note().trim();
    if (note != null && note.length() > 500) {
      throw ServiceException.validation("Keep the note under 500 characters.");
    }

    Process.Progress next =
        current.with(status, planned, done, doneBy, note, actor.who(), clock.instant());
    if (sameRecord(current, next)) {
      return;
    }
    process.saveProgress(next);

    support.record(
        actor, projectId, Audit.Scope.MODULE, "PROCESS",
        describe(stage, current, next), subModule.id(), null);
    support.bump(projectId);
  }

  // --- Rules -----------------------------------------------------------------

  /**
   * A stage that follows deliverables is not marked: its status is read off the cells. What is
   * left to a person is the plan, the note, and saying the stage does not apply here (skipped)
   * or that it does after all (back to not started, which hands it back to the cells).
   */
  private void requireTrackedChange(
      Process.Stage stage,
      Process.Progress current,
      ProgressChange change,
      List<String> tracked,
      UUID projectId) {
    boolean statusAllowed =
        change.status() == null
            || "skipped".equalsIgnoreCase(change.status().trim())
            || ("not_started".equalsIgnoreCase(change.status().trim())
                && current.status() == Process.Status.SKIPPED);
    boolean doneAllowed = !change.donePresent() || change.doneDate() == null;
    if (!statusAllowed || !doneAllowed) {
      throw ServiceException.conflict(
          "“" + stage.name() + "” follows " + columnNames(projectId, tracked)
              + " and moves on its own as those are updated. Mark it skipped if it does not apply here.");
    }
  }

  /** Keys of the project's columns that are on the grid now (their environment switched on). */
  private Set<String> liveColumnKeys(UUID projectId) {
    var config = projects.config(projectId);
    return projects.columns(projectId).stream()
        .filter(config::isActive)
        .map(column -> column.key())
        .collect(Collectors.toSet());
  }

  /** Known, de-duplicated, in grid order. */
  private List<String> cleanColumnKeys(UUID projectId, List<String> keys) {
    if (keys == null || keys.isEmpty()) {
      return List.of();
    }
    var columns = projects.columns(projectId).stream()
        .sorted(java.util.Comparator.comparingInt(column -> column.orderIndex()))
        .toList();
    Set<String> wanted = new HashSet<>();
    for (String key : keys) {
      String clean = key == null ? "" : key.trim();
      if (clean.isEmpty()) {
        continue;
      }
      if (columns.stream().noneMatch(column -> column.key().equals(clean))) {
        throw ServiceException.validation("There is no deliverable column “" + clean + "” in this project.");
      }
      wanted.add(clean);
    }
    List<String> ordered =
        columns.stream().map(column -> column.key()).filter(wanted::contains).toList();
    if (String.join(",", ordered).length() > 1000) {
      throw ServiceException.validation("That is too many columns for one stage.");
    }
    return ordered;
  }

  /** Not-required columns must be among the followed ones; kept in the followed order. */
  private List<String> cleanOptional(UUID projectId, List<String> keys, List<String> optional) {
    if (optional == null || optional.isEmpty()) {
      return List.of();
    }
    Set<String> wanted = new HashSet<>();
    for (String key : optional) {
      String clean = key == null ? "" : key.trim();
      if (clean.isEmpty()) {
        continue;
      }
      if (!keys.contains(clean)) {
        throw ServiceException.validation(
            "A column can only be not required for a stage that follows it: " + columnNames(projectId, List.of(clean)) + ".");
      }
      wanted.add(clean);
    }
    return keys.stream().filter(wanted::contains).toList();
  }

  /** "VALID.Y·LAB, VALID.Y·PROD (not required: VALID.Y·PRE)". */
  private String followingLine(UUID projectId, List<String> keys, List<String> optional) {
    List<String> required = keys.stream().filter(key -> !optional.contains(key)).toList();
    String line = columnNames(projectId, required.isEmpty() ? keys : required);
    return optional.isEmpty() || required.isEmpty()
        ? line
        : line + " (not required: " + columnNames(projectId, optional) + ")";
  }

  private String columnNames(UUID projectId, List<String> keys) {
    var byKey = projects.columns(projectId).stream()
        .collect(Collectors.toMap(column -> column.key(), column -> column, (a, b) -> a));
    return keys.stream()
        .map(key -> byKey.containsKey(key) ? byKey.get(key).displayLabel() : key)
        .collect(Collectors.joining(", "));
  }

  private void requireMayMark(Actor actor, Modules.SubModule subModule, Process.Stage stage) {
    if (actor.can(PermissionKey.ASSIGNMENT_MANAGE)) {
      return;
    }
    if (stage.roleId() != null) {
      if (roleIdsOf(actor).contains(stage.roleId())) {
        return;
      }
      throw ServiceException.forbidden(
          "“" + stage.name() + "” is marked by " + roleName(actor, stage.roleId()) + ".");
    }
    if (actor.can(PermissionKey.DELIVERABLE_UPDATE) || isAssigned(actor.userId(), subModule)) {
      return;
    }
    throw ServiceException.forbidden(
        "Only people working on " + subModule.label() + " can mark its process.");
  }

  private boolean isAssigned(UUID userId, Modules.SubModule subModule) {
    Set<UUID> subActivityIds = new HashSet<>();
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

  private Set<UUID> roleIdsOf(Actor actor) {
    return access.membershipsOf(actor.userId()).stream()
        .filter(membership -> membership.tenantId().equals(actor.tenantId()))
        .filter(
            membership ->
                membership.projectId() == null || membership.projectId().equals(actor.projectId()))
        .map(Tenancy.Membership::roleId)
        .collect(Collectors.toSet());
  }

  private void requireRole(Actor actor, UUID roleId) {
    if (roleId == null) {
      return;
    }
    boolean known = access.roles(actor.tenantId()).stream().anyMatch(role -> role.id().equals(roleId));
    if (!known) {
      throw ServiceException.validation("That team does not exist in this organisation.");
    }
  }

  private String roleName(Actor actor, UUID roleId) {
    if (roleId == null) {
      return "anybody on the sub-module";
    }
    return access.roles(actor.tenantId()).stream()
        .filter(role -> role.id().equals(roleId))
        .map(Tenancy.Role::name)
        .findFirst()
        .orElse("another team");
  }

  private Process.Stage stageOf(UUID projectId, UUID stageId) {
    if (stageId == null) {
      throw ServiceException.validation("Say which stage.");
    }
    return process
        .findStage(projectId, stageId)
        .orElseThrow(() -> ServiceException.notFound("That stage is not in this project."));
  }

  private static String cleanName(String name) {
    String clean = name == null ? "" : name.trim().replaceAll("\\s+", " ");
    if (clean.isEmpty()) {
      throw ServiceException.validation("A stage needs a name.");
    }
    if (clean.length() > 80) {
      throw ServiceException.validation("Keep the stage name under 80 characters.");
    }
    return clean;
  }

  private static String cleanDescription(String description) {
    String clean = description == null ? "" : description.trim();
    if (clean.length() > 300) {
      throw ServiceException.validation("Keep the description under 300 characters.");
    }
    return clean;
  }

  private static void requireUniqueName(List<Process.Stage> existing, String name, UUID except) {
    boolean taken =
        existing.stream()
            .anyMatch(stage -> !stage.id().equals(except) && stage.name().equalsIgnoreCase(name));
    if (taken) {
      throw ServiceException.conflict("There is already a stage called “" + name + "”.");
    }
  }

  private static boolean sameRecord(Process.Progress a, Process.Progress b) {
    return a.status() == b.status()
        && Objects.equals(a.plannedDate(), b.plannedDate())
        && Objects.equals(a.doneDate(), b.doneDate())
        && Objects.equals(a.note() == null ? "" : a.note(), b.note() == null ? "" : b.note());
  }

  private static String describe(Process.Stage stage, Process.Progress before, Process.Progress after) {
    List<String> parts = new ArrayList<>();
    if (before.status() != after.status()) {
      parts.add(label(before.status()) + " → " + label(after.status()));
    }
    if (!Objects.equals(before.plannedDate(), after.plannedDate())) {
      parts.add(after.plannedDate() == null ? "planned date cleared" : "planned " + after.plannedDate());
    }
    if (after.status() == Process.Status.DONE
        && before.status() == Process.Status.DONE
        && !Objects.equals(before.doneDate(), after.doneDate())) {
      parts.add("done date " + after.doneDate());
    }
    String beforeNote = before.note() == null ? "" : before.note();
    String afterNote = after.note() == null ? "" : after.note();
    if (!beforeNote.equals(afterNote)) {
      parts.add(afterNote.isEmpty() ? "note cleared" : "note: " + abbreviate(afterNote));
    }
    return stage.name() + ": " + String.join(", ", parts);
  }

  private static String label(Process.Status status) {
    return switch (status) {
      case NOT_STARTED -> "not started";
      case IN_PROGRESS -> "in progress";
      case DONE -> "done";
      case SKIPPED -> "skipped";
    };
  }

  private static String abbreviate(String text) {
    return text.length() <= 80 ? text : text.substring(0, 77) + "…";
  }
}
