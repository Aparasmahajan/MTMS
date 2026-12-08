package io.mtms.application.usecase;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.AllocationRepository;
import io.mtms.application.port.ProjectRepository;
import io.mtms.domain.AllocationMath;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Allocations;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.view.AllocationsView;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * How much of each person's time each project holds (Phase 6f).
 *
 * <ul>
 *   <li><strong>See</strong>: {@code allocation.view} on the open project (its admins), or held
 *       organisation-wide (Org admin, Admin of all projects), or the super admin. Everybody in the
 *       organisation is listed, so a project's admin can see who is free; notes only where the
 *       reader manages the project or sees the whole organisation.
 *   <li><strong>Set</strong>: {@code allocation.manage} on that project. Only out of free time:
 *       a change that would take somebody past 100% is refused, unless the reader holds it
 *       organisation-wide and says they mean it. Lowering is always allowed.
 *   <li><strong>Move</strong> between projects: accepting a share request
 *       ({@link RequestUseCases}), which calls {@link #transfer}.
 * </ul>
 */
@Service
public class AllocationUseCases {

  private static final int MAX_NOTE = 300;

  private final AllocationRepository allocations;
  private final AccessRepository access;
  private final ProjectRepository projects;
  private final MutationSupport mutations;

  public AllocationUseCases(
      AllocationRepository allocations,
      AccessRepository access,
      ProjectRepository projects,
      MutationSupport mutations) {
    this.allocations = allocations;
    this.access = access;
    this.projects = projects;
    this.mutations = mutations;
  }

  // ---------------------------------------------------------------------------
  // Reading
  // ---------------------------------------------------------------------------

  @Transactional(readOnly = true)
  public AllocationsView view(Actor actor, LocalDate today) {
    boolean wholeOrganisation =
        actor.isSuperAdmin() || orgWide(actor).contains(PermissionKey.ALLOCATION_VIEW);
    if (!wholeOrganisation && !actor.can(PermissionKey.ALLOCATION_VIEW)) {
      throw ServiceException.forbidden(PermissionKey.ALLOCATION_VIEW.deniedReason());
    }

    List<Projects.Project> all = projects.findAllByTenant(actor.tenantId());
    Map<UUID, Projects.Project> byId = new HashMap<>();
    all.forEach(project -> byId.put(project.id(), project));
    Set<UUID> manageable = manageable(actor, all);

    Map<UUID, List<Allocations.Allocation>> rowsByUser =
        allocations.byTenant(actor.tenantId()).stream()
            .filter(row -> row.reaches(today))
            .collect(Collectors.groupingBy(Allocations.Allocation::userId));

    Map<UUID, List<Tenancy.Membership>> membershipsByUser =
        access.memberships(actor.tenantId()).stream()
            .collect(Collectors.groupingBy(Tenancy.Membership::userId));

    List<AllocationsView.PersonRow> people = new ArrayList<>();
    for (Tenancy.User user : access.findUsers(actor.tenantId())) {
      if (user.status() == Tenancy.UserStatus.DEACTIVATED) {
        continue;
      }
      List<Allocations.Allocation> rows = rowsByUser.getOrDefault(user.id(), List.of());
      List<Tenancy.Membership> memberships = membershipsByUser.getOrDefault(user.id(), List.of());
      int heldToday = rows.stream().filter(row -> row.covers(today)).mapToInt(Allocations.Allocation::percent).sum();
      people.add(
          new AllocationsView.PersonRow(
              user.id().toString(),
              user.displayName(),
              user.email(),
              user.status().name().toLowerCase(java.util.Locale.ROOT),
              memberships.stream().anyMatch(m -> m.projectId() == null),
              memberships.stream()
                  .map(Tenancy.Membership::projectId)
                  .filter(java.util.Objects::nonNull)
                  .distinct()
                  .map(UUID::toString)
                  .toList(),
              heldToday,
              Math.max(0, 100 - heldToday),
              rows.stream()
                  .sorted(
                      Comparator.comparing(
                              (Allocations.Allocation row) ->
                                  byId.containsKey(row.projectId()) ? byId.get(row.projectId()).key() : "")
                          .thenComparing(Allocations.Allocation::fromDate))
                  .map(
                      row ->
                          new AllocationsView.Row(
                              row.projectId().toString(),
                              byId.containsKey(row.projectId()) ? byId.get(row.projectId()).key() : "—",
                              row.percent(),
                              row.fromDate().toString(),
                              row.toDate() == null ? null : row.toDate().toString(),
                              wholeOrganisation || manageable.contains(row.projectId()) ? row.note() : null,
                              row.setBy(),
                              row.setAt().toString()))
                  .toList()));
    }
    people.sort(Comparator.comparing(AllocationsView.PersonRow::displayName, String.CASE_INSENSITIVE_ORDER));

    return new AllocationsView(
        today.toString(),
        all.stream()
            .sorted(Comparator.comparing(Projects.Project::key))
            .map(p -> new AllocationsView.ProjectRef(p.id().toString(), p.key(), p.name(), p.archived()))
            .toList(),
        people,
        manageable.stream().map(UUID::toString).toList(),
        orgWide(actor).contains(PermissionKey.ALLOCATION_MANAGE));
  }

  // ---------------------------------------------------------------------------
  // Setting
  // ---------------------------------------------------------------------------

  /**
   * Sets one project's share of one person from {@code from} to {@code to} (null: no end);
   * {@code percent} 0 ends it. Days outside the range keep what they had.
   */
  @Transactional
  public void set(
      Actor actor,
      UUID userId,
      UUID projectId,
      int percent,
      LocalDate from,
      LocalDate to,
      String rawNote,
      boolean overAllocate,
      LocalDate today) {

    Projects.Project project = project(actor, projectId);
    if (!holdsOn(actor, project.id()).contains(PermissionKey.ALLOCATION_MANAGE)) {
      throw ServiceException.forbidden(
          "You do not have set people's allocation (allocation.manage) on " + project.key() + ".");
    }
    Tenancy.User person = person(actor, userId);
    checkPercent(percent, true);
    checkDates(from, to, today);
    String note = rawNote == null ? "" : rawNote.trim();
    if (note.length() > MAX_NOTE) {
      throw ServiceException.validation("A note is at most " + MAX_NOTE + " characters.");
    }

    List<Allocations.Allocation> mine = allocations.byUser(actor.tenantId(), person.id());
    List<Allocations.Allocation> here =
        mine.stream().filter(row -> row.projectId().equals(project.id())).toList();
    List<Allocations.Allocation> elsewhere =
        mine.stream().filter(row -> !row.projectId().equals(project.id())).toList();

    List<AllocationMath.Span> spans = AllocationMath.rewrite(here, from, to, old -> percent, note);
    int peak = AllocationMath.peak(elsewhere, spans, from, to);
    boolean raises = percent > AllocationMath.least(here, from, to);
    if (peak > 100 && raises) {
      boolean mayOver = orgWide(actor).contains(PermissionKey.ALLOCATION_MANAGE);
      if (!(overAllocate && mayOver)) {
        int free = Math.max(0, 100 - AllocationMath.peak(elsewhere, List.of(), from, to));
        String holders =
            elsewhere.stream()
                .filter(row -> overlaps(row, from, to))
                .map(row -> projectKey(actor.tenantId(), row.projectId()))
                .distinct()
                .sorted()
                .collect(Collectors.joining(", "));
        throw ServiceException.validation(
            person.displayName() + " has " + free + "% free " + when(from, to) + ", not " + percent
                + "%."
                + (holders.isEmpty() ? "" : " Ask " + holders + " for more, with a share request.")
                + (mayOver ? " Or tick over-allocate if it is meant." : ""));
      }
    }

    store(actor, person.id(), project.id(), here, spans);
    mutations.recordProjectChange(
        actor,
        project.id(),
        "Allocation",
        person.displayName() + ": "
            + (percent == 0 ? "no share" : percent + "%") + " " + when(from, to)
            + (peak > 100 && raises ? " (over-allocated: " + peak + "% in all)" : ""));
    mutations.bump(project.id());
  }

  /**
   * Moves {@code percent} of a person's time from one project to another over a run of days: what
   * accepting a share request does. The giving project must hold at least that much on every one
   * of those days. Permission is the caller's to check.
   */
  @Transactional
  public void transfer(
      Actor actor,
      UUID userId,
      UUID fromProjectId,
      UUID toProjectId,
      int percent,
      LocalDate from,
      LocalDate to) {

    Tenancy.User person = person(actor, userId);
    String giving = projectKey(actor.tenantId(), fromProjectId);
    String taking = projectKey(actor.tenantId(), toProjectId);
    List<Allocations.Allocation> mine = allocations.byUser(actor.tenantId(), person.id());
    List<Allocations.Allocation> givingRows =
        mine.stream().filter(row -> row.projectId().equals(fromProjectId)).toList();
    List<Allocations.Allocation> takingRows =
        mine.stream().filter(row -> row.projectId().equals(toProjectId)).toList();

    int held = AllocationMath.least(givingRows, from, to);
    if (held < percent) {
      throw ServiceException.validation(
          giving + " holds only " + held + "% of " + person.displayName() + " " + when(from, to)
              + ", so it cannot give " + percent + "%.");
    }
    store(
        actor, person.id(), fromProjectId, givingRows,
        AllocationMath.rewrite(givingRows, from, to, old -> old - percent, "Gave " + percent + "% to " + taking));
    store(
        actor, person.id(), toProjectId, takingRows,
        AllocationMath.rewrite(takingRows, from, to, old -> old + percent, "From " + giving + ", by request"));

    String what = person.displayName() + ": " + percent + "% moved from " + giving + " to " + taking + " " + when(from, to);
    mutations.recordProjectChange(actor, fromProjectId, "Allocation", what);
    mutations.recordProjectChange(actor, toProjectId, "Allocation", what);
    mutations.bump(fromProjectId);
    mutations.bump(toProjectId);
  }

  /** The least a project holds of a person from {@code from} to {@code to}. */
  @Transactional(readOnly = true)
  public int held(UUID tenantId, UUID userId, UUID projectId, LocalDate from, LocalDate to) {
    return AllocationMath.least(
        allocations.byUser(tenantId, userId).stream()
            .filter(row -> row.projectId().equals(projectId))
            .toList(),
        from,
        to);
  }

  // ---------------------------------------------------------------------------

  /** Rows that are exactly as they were keep their id and stamp; the rest are stamped now. */
  private void store(
      Actor actor,
      UUID userId,
      UUID projectId,
      List<Allocations.Allocation> before,
      List<AllocationMath.Span> spans) {
    Instant now = Instant.now();
    List<Allocations.Allocation> rows = new ArrayList<>();
    for (AllocationMath.Span span : spans) {
      Optional<Allocations.Allocation> same =
          before.stream()
              .filter(
                  row ->
                      row.percent() == span.percent()
                          && row.fromDate().equals(span.from())
                          && java.util.Objects.equals(row.toDate(), span.to())
                          && row.note().equals(span.note()))
              .findFirst();
      rows.add(
          same.orElseGet(
              () ->
                  new Allocations.Allocation(
                      UUID.randomUUID(), actor.tenantId(), userId, projectId, span.percent(),
                      span.from(), span.to(), span.note(), actor.who(), now)));
    }
    allocations.replace(actor.tenantId(), userId, projectId, rows);
  }

  static void checkPercent(int percent, boolean zeroAllowed) {
    if (percent < (zeroAllowed ? 0 : Allocations.STEP) || percent > 100 || percent % Allocations.STEP != 0) {
      throw ServiceException.validation(
          "A share is " + (zeroAllowed ? "0" : String.valueOf(Allocations.STEP)) + " to 100%, in steps of "
              + Allocations.STEP + ".");
    }
  }

  /**
   * A change starts today or later: what was held in the past stays as it was. Yesterday is let
   * through, because the reader's today can be the server's yesterday.
   */
  static void checkDates(LocalDate from, LocalDate to, LocalDate today) {
    if (from == null) {
      throw ServiceException.validation("Say from when.");
    }
    if (from.isBefore(today.minusDays(1))) {
      throw ServiceException.validation("A share starts today or later; the past stays as it was.");
    }
    if (to != null && to.isBefore(from)) {
      throw ServiceException.validation("The end date is before the start.");
    }
  }

  static String when(LocalDate from, LocalDate to) {
    return to == null ? "from " + from : "from " + from + " to " + to;
  }

  private static boolean overlaps(Allocations.Allocation row, LocalDate from, LocalDate to) {
    return row.reaches(from) && (to == null || !row.fromDate().isAfter(to));
  }

  private Projects.Project project(Actor actor, UUID projectId) {
    Projects.Project project =
        projects
            .findById(actor.tenantId(), projectId)
            .orElseThrow(() -> ServiceException.notFound("That project does not exist."));
    if (project.archived()) {
      throw ServiceException.validation(project.key() + " is archived.");
    }
    return project;
  }

  private Tenancy.User person(Actor actor, UUID userId) {
    Tenancy.User person =
        access
            .findUser(actor.tenantId(), userId)
            .orElseThrow(() -> ServiceException.notFound("That person is not in this organisation."));
    if (person.status() == Tenancy.UserStatus.DEACTIVATED) {
      throw ServiceException.validation(person.displayName() + " has been removed from the organisation.");
    }
    return person;
  }

  private String projectKey(UUID tenantId, UUID projectId) {
    return projects.findById(tenantId, projectId).map(Projects.Project::key).orElse("a project");
  }

  private Set<UUID> manageable(Actor actor, List<Projects.Project> all) {
    Set<UUID> result = new LinkedHashSet<>();
    for (Projects.Project project : all) {
      if (!project.archived() && holdsOn(actor, project.id()).contains(PermissionKey.ALLOCATION_MANAGE)) {
        result.add(project.id());
      }
    }
    return result;
  }

  /** What somebody holds on one project: their organisation-wide roles plus their roles there. */
  Set<PermissionKey> holdsOn(Actor actor, UUID projectId) {
    Set<PermissionKey> held = EnumSet.noneOf(PermissionKey.class);
    access.membershipsOf(actor.userId()).stream()
        .filter(m -> m.tenantId().equals(actor.tenantId()))
        .filter(m -> m.projectId() == null || m.projectId().equals(projectId))
        .map(m -> access.role(actor.tenantId(), m.roleId()))
        .flatMap(Optional::stream)
        .forEach(role -> held.addAll(role.permissions()));
    return held;
  }

  private Set<PermissionKey> orgWide(Actor actor) {
    Set<PermissionKey> held = EnumSet.noneOf(PermissionKey.class);
    access.membershipsOf(actor.userId()).stream()
        .filter(m -> m.tenantId().equals(actor.tenantId()) && m.projectId() == null)
        .map(m -> access.role(actor.tenantId(), m.roleId()))
        .flatMap(Optional::stream)
        .forEach(role -> held.addAll(role.permissions()));
    return held;
  }
}
