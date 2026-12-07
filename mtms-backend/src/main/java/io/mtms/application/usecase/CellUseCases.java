package io.mtms.application.usecase;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.port.SubModuleRepository;
import io.mtms.application.port.ProjectRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.StatusVocabulary;
import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Projects;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Changing a deliverable status — the interaction the whole application is built around.
 *
 * <p>Clicking a cell advances it through its column's configured statuses and wraps. No modal, no
 * dropdown: the sheet this replaced was edited by people on calls, and a click that takes one
 * gesture gets done while a form that takes six does not.
 */
@Service
public class CellUseCases {

  private final ProjectRepository projects;
  private final SubModuleRepository modules;
  private final SubModuleReadiness readiness;
  private final MutationSupport support;

  public CellUseCases(
      ProjectRepository projects,
      SubModuleRepository modules,
      SubModuleReadiness readiness,
      MutationSupport support) {
    this.projects = projects;
    this.modules = modules;
    this.readiness = readiness;
    this.support = support;
  }

  public record AdvanceCommand(
      UUID subModuleId, UUID subActivityId, String columnKey, String explicitStatus) {}

  /**
   * Advances one cell.
   *
   * @param command {@code explicitStatus} is optional. Omitted, the cell advances through its
   *     column's cycle — which is what the matrix sends. Supplied, it is honoured only if the
   *     column allows it, because a client is not permitted to invent a status.
   */
  @Transactional
  public void advance(Actor actor, AdvanceCommand command) {
    actor.require(PermissionKey.DELIVERABLE_UPDATE);

    UUID projectId = actor.projectId();
    Modules.SubModule module = requireSubModule(projectId, command.subModuleId());
    Projects.DeliverableColumn column = requireColumn(projectId, command.columnKey());

    if (module.isClosed()) {
      throw ServiceException.badRequest(
          "This module is closed. Reopen it before changing a deliverable.");
    }

    List<Modules.SubActivity> subs = modules.subActivities(module.id());

    // A sub-module with sub-activities has no row of its own — its cells are a roll-up. Refused
    // here as well as disabled in the UI, because the UI is not the enforcement point.
    if (command.subActivityId() == null && !subs.isEmpty()) {
      throw ServiceException.badRequest(
          "This sub-module has sub-activities, so its row is a roll-up. Change a sub-activity instead.");
    }
    if (command.subActivityId() != null
        && subs.stream().noneMatch(sub -> sub.id().equals(command.subActivityId()))) {
      throw ServiceException.notFound("That sub-activity is not on this sub-module.");
    }

    String current =
        modules
            .cell(module.id(), command.subActivityId(), column.key())
            .map(Modules.Cell::status)
            .orElse(StatusVocabulary.BLANK);

    String next;
    if (command.explicitStatus() != null) {
      if (!column.allowed().contains(command.explicitStatus())
          && !StatusVocabulary.NOT_REQUIRED.equals(command.explicitStatus())) {
        throw ServiceException.validation(
            column.label()
                + " cannot take that status. It allows: "
                + column.allowed().stream()
                    .map(key -> StatusVocabulary.statusEntry(key).label())
                    .reduce((a, b) -> a + ", " + b)
                    .orElse("nothing")
                + ", or Not required.");
      }
      next = command.explicitStatus();
    } else {
      next = StatusVocabulary.nextStatus(current, column.allowed());
    }

    modules.upsertCell(
        new Modules.Cell(
            module.id(),
            command.subActivityId(),
            column.key(),
            next,
            actor.who(),
            Instant.now()));

    support.record(
        actor,
        projectId,
        Audit.Scope.CELL,
        column.label(),
        StatusVocabulary.statusEntry(current).label()
            + " → "
            + StatusVocabulary.statusEntry(next).label(),
        module.id(),
        command.subActivityId());

    // Partitioned by sub-module, so a consumer sees one sub-module's cell changes in the order they
    // happened even when several people are editing different sub-modules at once.
    support.emit(
        actor,
        projectId,
        Audit.DomainEventName.CELL_CHANGED,
        module.id().toString(),
        Map.of(
            "module_id", module.id().toString(),
            "column_key", column.key(),
            "from", current,
            "to", next));

    support.bump(projectId);
  }

  /**
   * DevOps confirming the whole row at once.
   *
   * <p>Sets every <em>counted</em> column to its done status. Columns whose vocabulary has no
   * done status are skipped rather than forced — a column that only goes "not raised → raised"
   * has no notion of being loaded in prod, and inventing one would put a tick where nothing
   * happened.
   */
  @Transactional
  public int confirmLoadedInProd(Actor actor, UUID subModuleId) {
    actor.require(PermissionKey.PROD_CONFIRM);

    UUID projectId = actor.projectId();
    Modules.SubModule module = requireSubModule(projectId, subModuleId);
    if (module.isClosed()) {
      throw ServiceException.badRequest("This module is closed.");
    }

    List<Modules.SubActivity> subs = modules.subActivities(module.id());
    List<UUID> targets = subs.isEmpty() ? java.util.Collections.singletonList(null)
        : subs.stream().map(Modules.SubActivity::id).toList();

    Instant at = Instant.now();
    int changed = 0;

    for (Projects.DeliverableColumn column : projects.columns(projectId)) {
      if (!column.counts()) {
        continue;
      }
      String done =
          column.allowed().stream()
              .filter(status -> StatusVocabulary.toneOf(status) == StatusVocabulary.Tone.DONE)
              .findFirst()
              .orElse(null);
      if (done == null) {
        continue;
      }

      for (UUID target : targets) {
        String current =
            modules
                .cell(module.id(), target, column.key())
                .map(Modules.Cell::status)
                .orElse(StatusVocabulary.BLANK);

        // A deliverable marked not required stays that way: confirming the row is not a claim
        // that something which does not apply was loaded.
        if (Objects.equals(current, done) || StatusVocabulary.NOT_REQUIRED.equals(current)) {
          continue;
        }
        modules.upsertCell(
            new Modules.Cell(module.id(), target, column.key(), done, actor.who(), at));
        changed++;
      }
    }

    if (changed > 0) {
      support.record(
          actor,
          projectId,
          Audit.Scope.MODULE,
          "MODULE",
          "confirmed loaded in prod — " + changed + (changed == 1 ? " cell" : " cells") + " set",
          module.id(),
          null);

      support.emit(
          actor,
          projectId,
          Audit.DomainEventName.DEPLOYMENT_CONFIRMED,
          module.id().toString(),
          Map.of("module_id", module.id().toString(), "cells_changed", changed));

      support.bump(projectId);
    }
    return changed;
  }

  /**
   * FNI sign-off: closes a sub-module, or reopens one.
   *
   * <p>Closing is gated on readiness <strong>recomputed from storage</strong>, never on a number
   * the client sent. That is the point of the gate — the client already knows the percentage and
   * could simply lie about it.
   */
  @Transactional
  public void signOffFni(Actor actor, UUID subModuleId, boolean close) {
    actor.require(PermissionKey.FNI_SIGNOFF);

    UUID projectId = actor.projectId();
    Modules.SubModule module = requireSubModule(projectId, subModuleId);

    if (close) {
      List<String> blockers = readiness.fniBlockers(projectId, subModuleId);
      if (!blockers.isEmpty()) {
        throw ServiceException.badRequest("Blocked — " + String.join("; ", blockers));
      }

      modules.update(
          new Modules.SubModule(
              module.id(), module.projectId(), module.moduleName(), module.name(),
              module.libraryEntryId(), module.owner(), module.fniTargetDate(),
              Instant.now(), actor.who(), module.createdAt()));

      support.emit(
          actor,
          projectId,
          Audit.DomainEventName.MODULE_CLOSED,
          module.id().toString(),
          Map.of(
              "module_id", module.id().toString(),
              "module_name", module.moduleName(),
              "name", module.name()));
    } else {
      modules.update(
          new Modules.SubModule(
              module.id(), module.projectId(), module.moduleName(), module.name(),
              module.libraryEntryId(), module.owner(), module.fniTargetDate(),
              null, null, module.createdAt()));
    }

    support.record(
        actor,
        projectId,
        Audit.Scope.MODULE,
        "FNI",
        close ? "FNI signed off — module closed" : "module reopened",
        module.id(),
        null);

    support.bump(projectId);
  }

  private Modules.SubModule requireSubModule(UUID projectId, UUID subModuleId) {
    return modules
        .find(projectId, subModuleId)
        .orElseThrow(() -> ServiceException.notFound("That module is not in this project."));
  }

  private Projects.DeliverableColumn requireColumn(UUID projectId, String columnKey) {
    return projects
        .column(projectId, columnKey)
        .orElseThrow(() -> ServiceException.notFound("That column is not configured here."));
  }
}
