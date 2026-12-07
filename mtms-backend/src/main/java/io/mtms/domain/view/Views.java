package io.mtms.domain.view;

import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Projects;
import java.util.List;

/**
 * Denormalised views, as the UI consumes them.
 *
 * <p>A port of {@code lib/shared/views.ts}. The wire carries <em>facts</em> — status, who,
 * when, whether a cell is a roll-up — and never presentation. Every glyph, tone and tooltip is
 * derived on the client from those facts by one function, so the matrix and the sub-module detail
 * cannot disagree about what a cell looks like.
 *
 * <p>Field names are camelCase here and snake_case on the wire; the naming strategy is set once
 * in {@code application.yml} rather than annotated onto two hundred fields.
 */
public final class Views {

  private Views() {}

  /**
   * @param rolledUp true when the value is derived from subActivities and must not be edited
   *     directly. The client disables the cell and opens the sub-activities instead.
   */
  public record CellView(
      String columnKey,
      String status,
      boolean rolledUp,
      int subActivityCount,
      String changedBy,
      String changedAt) {}

  /**
   * @param stepLists the checklists attached to this sub-activity specifically. A list normally
   *     sits on the activity above; these are the ones an admin pushed down because this piece
   *     genuinely differs.
   */
  public record SubActivityView(
      String id,
      String name,
      int readiness,
      List<CellView> cells,
      List<StepViews.StepListView> stepLists,
      List<OwnerGroupView> owners,
      List<ThreadView> threads) {}

  public record LinkView(String id, String type, String label, String url) {}

  public record RunView(
      String childReqId, List<Modules.RunPhase> phases, List<Modules.Artifact> artifacts) {}

  /**
   * @param missing counted columns not yet done, by label — the "missing X, Y, Z" line under a
   *     sub-module's name.
   * @param blankCount how many cells nobody has filled in. Tracked separately from "not done"
   *     because they are different problems: one is work outstanding, the other is a gap in the
   *     record.
   */
  public record SubModuleView(
      String id,
      String moduleName,
      String name,
      String owner,
      String fniTargetDate,
      boolean closed,
      String closedBy,
      int readiness,
      int stageIndex,
      List<String> missing,
      int blankCount,
      List<CellView> cells,
      List<SubActivityView> subActivities,
      List<LinkView> links,
      /**
       * The checklists attached to this sub-module. Separate from the matrix rather than folded
       * into it: the matrix is the common set of deliverables every sub-module shares, and a
       * checklist is the specific process one use case follows. They sit side by side and
       * neither replaces the other.
       */
      List<StepViews.StepListView> stepLists,
      /**
       * One overall owner plus one per team. Separate from {@code owner} above, which is the
       * single typed-in name the matrix still shows: that one is a string and supersedes
       * nothing, these are real accounts and are what a notification could ever reach.
       */
      List<OwnerGroupView> owners,
      /** Topics raised on this sub-module, newest first. */
      List<ThreadView> threads,
      RunView lastRun,
      /** The project's process stages, in order, with where this sub-module stands on each. */
      List<ProcessStepView> process) {}

  /**
   * One process stage on one sub-module.
   *
   * @param daysLate done after the plan, or still open past it; zero when on time or unplanned.
   * @param canMark whether the reader may change the status, done date and note. Planning needs
   *     {@code assignment.manage}, which the client already has in its permissions.
   */
  public record ProcessStepView(
      String stageId,
      String name,
      String description,
      String roleId,
      String roleName,
      String status,
      String plannedDate,
      String doneDate,
      String doneBy,
      String note,
      String updatedBy,
      String updatedAt,
      long daysLate,
      boolean canMark,
      /**
       * True when the status is read off deliverable cells rather than marked: the stage follows
       * columns. Only planned date, note and skipped are then set by hand.
       */
      boolean tracked) {}

  /**
   * A stage as the admin configures it.
   *
   * @param columnKeys the deliverable columns it follows; empty when it is marked by hand.
   * @param optionalColumnKeys the followed columns that are not required for it to be done.
   */
  public record ProcessStageView(
      String id,
      String name,
      String description,
      String roleId,
      String roleName,
      int orderIndex,
      boolean archived,
      List<String> columnKeys,
      List<String> optionalColumnKeys) {}

  /**
   * @param subModuleLabel "CFX · 128_TGRP…", or "—" when the change was not about one sub-module.
   */
  public record AuditView(
      String id,
      String scope,
      String subModuleId,
      String subModuleLabel,
      String label,
      String what,
      String who,
      String at) {}

  public record LibraryView(
      String id,
      String moduleName,
      String name,
      String version,
      int subActivityCount,
      int usedInProjects,
      boolean inThisProject) {}

  /**
   * @param hidden the role is not offered in any picker — owner lists, "who may tick this
   *     step", the member role selector. It is still sent, because rows already pointing at it
   *     have to render with a name rather than an id, and because an admin needs to be able to
   *     bring it back.
   * @param memberCount how many people hold it. Hiding a role somebody still holds is refused,
   *     and the screen says why before they try.
   * @param memberNames who they are, alphabetical. Lets a hover say more than a count without
   *     a second request — there are never more than a few dozen people in one of these
   *     organisations, so sending the names costs nothing worth saving.
   */
  public record RoleView(
      String id,
      String key,
      String name,
      String note,
      List<String> permissions,
      boolean isSystem,
      boolean hidden,
      int memberCount,
      List<String> memberNames) {}

  /**
   * One person in the organisation, as the Access screen's organisation table needs them.
   *
   * <p>More than a name and a status, because that table became a place to <em>manage</em>
   * membership rather than only list it. What it needs and could not previously get: whether
   * there is an organisation-wide row to edit, how many projects the person is on, and whether
   * the reader is allowed to remove them.
   *
   * @param orgWideMembershipId the organisation-wide row, or null when there is none. Null, not
   *     absent-meaning-false: the screen edits this row by id, and an id it does not have is the
   *     difference between showing a role picker and showing a grant button.
   * @param projectCount how many projects they are on by a per-project membership. Org-wide
   *     access is not counted here — it is the other field — because "on every project" and
   *     "on four projects" are different facts and adding them together hides both.
   * @param removable false when the reader may not remove them from the organisation, with
   *     {@code lockedReason} saying why. Gating rather than hiding: a control that vanishes
   *     teaches nothing, and the three reasons here (it is you, they are a super admin, they
   *     are already removed) are all things worth reading.
   * @param outranked true when they hold a permission the reader does not hold organisation-wide.
   *     The service then refuses to remove them, reset their password or change their
   *     organisation-wide access, so the screen greys those out rather than offering them.
   */
  public record OrgUserView(
      String id,
      String displayName,
      String email,
      String roleName,
      String scope,
      String status,
      String orgWideMembershipId,
      String orgWideRoleId,
      int projectCount,
      boolean superAdmin,
      boolean removable,
      String lockedReason,
      boolean outranked) {}

  /**
   * One person's access to the project currently open.
   *
   * @param membershipId the membership row, which is what gets changed or removed — not the
   *     user id, because one user may hold two memberships.
   * @param orgWide true when the access comes from an organisation-wide membership.
   * @param editable org-wide access cannot be edited from a project screen, and nobody may
   *     remove their own access. The reason travels with the flag so the disabled control can
   *     state it rather than just sitting there greyed out.
   */
  public record MemberView(
      String membershipId,
      String userId,
      String displayName,
      String email,
      String roleId,
      String roleName,
      boolean orgWide,
      String status,
      boolean editable,
      String lockedReason) {}

  public record InvitationView(
      String id, String email, String displayName, String roleName, String scope, String state) {}

  /**
   * A column plus what the Configure screen needs to warn about it.
   *
   * @param offVocabulary stored cells holding a status this column no longer allows. Editing a
   *     column's allowed statuses never rewrites cells already filled in — that would destroy
   *     the record of what was actually loaded — so a cell can outlive its column's vocabulary,
   *     and Configure says so rather than hiding it.
   */
  /**
   * @param active whether the column is on the grid and in the maths. False only for a column
   *     whose environment is switched off. Derived, never stored — the flag lives on the
   *     environment, so turning preprod back on brings all six of its columns back at once.
   *     Every column is still projected onto every sub-module, inactive ones included, so the cells
   *     behind a hidden environment stay addressable and come back untouched.
   */
  public record ColumnView(
      String id,
      String projectId,
      String key,
      String label,
      String full,
      List<String> allowed,
      boolean counts,
      int orderIndex,
      String environment,
      String groupKey,
      String groupLabel,
      int offVocabulary,
      boolean active) {

    public static ColumnView of(
        Projects.DeliverableColumn column, int offVocabulary, boolean active) {
      return new ColumnView(
          column.id().toString(),
          column.projectId().toString(),
          column.key(),
          column.label(),
          column.full(),
          column.allowed(),
          column.counts(),
          column.orderIndex(),
          column.environment(),
          column.groupKey(),
          column.groupLabel(),
          offVocabulary,
          active);
    }
  }

  /**
   * One message in the reader's inbox.
   *
   * @param link a path, not a URL. The service does not know its own public address, and the
   *     client reading this is already at the right origin.
   * @param projectId the project {@code link} belongs to, or null for one that belongs to none.
   *     The inbox spans the organisation and the link is project-relative, so following it from
   *     another project opened the wrong project's page — or a 404.
   */
  public record NotificationView(
      String id,
      String kind,
      String title,
      String body,
      String link,
      String at,
      boolean unread,
      String projectId) {}

  /**
   * @param mentionsMe the reader was named in it. The one thing a screen can do about a mention
   *     until there is a mail transport: show it where they will see it.
   */
  public record ThreadCommentView(
      String id, String author, String body, String createdAt, boolean mine, boolean mentionsMe) {}

  /**
   * One topic, with everything said on it — and, since every topic is a ticket, its type, stage
   * and assignee.
   *
   * <p>Lateness is not sent, for the reason {@link AssignmentView} gives: it depends on today and
   * a cached snapshot can outlive a midnight. The screen works it out from {@code dueDate} and
   * {@code stageCategory}; {@code inStageSince} likewise, for days in the current stage.
   *
   * @param mentionsMe the reader was named anywhere in the thread, so the list can mark it
   *     before they open it.
   * @param number the project's running number, "#12". 0 for a thread not numbered yet.
   * @param subModuleId the sub-module this is on, directly or through a sub-activity; null on a
   *     module.
   * @param canMove the reader may change its stage: the assignee, or somebody who manages
   *     tickets. The {@code can*} flags only disable controls; the server re-checks each one.
   * @param history every stage change, assignment and edit, oldest first.
   */
  public record ThreadView(
      String id,
      String topic,
      String openedBy,
      String openedAt,
      boolean mine,
      boolean mentionsMe,
      List<ThreadCommentView> comments,
      int number,
      String type,
      String stageId,
      String stageLabel,
      String stageCategory,
      String assigneeId,
      String assigneeName,
      String severity,
      String dueDate,
      String resolvedAt,
      Integer delayDays,
      String cause,
      String ticketKey,
      String ticketUrl,
      String childReqId,
      String phase,
      String inStageSince,
      String scopeType,
      String scopeId,
      String scopeLabel,
      String moduleName,
      String subModuleId,
      boolean canMove,
      boolean canAssign,
      boolean canEdit,
      boolean canArchive,
      List<TicketEventView> history) {}

  /** One thing that happened to a ticket. */
  public record TicketEventView(String id, String kind, String what, String by, String at) {}

  /**
   * A ticket stage as the admin configures it.
   *
   * @param category open, active or closed: what the stage means, whatever it is called.
   * @param tickets how many live tickets are in it now — an archived stage with tickets in it
   *     still shows on the board.
   */
  public record TicketStageView(
      String id, String label, String category, int orderIndex, boolean archived, int tickets) {}

  /**
   * How long tickets spend in one stage, from the stage history.
   *
   * @param medianDays over finished stays only; null until one has finished.
   * @param measured how many finished stays the median is over.
   * @param current how many tickets are in the stage now.
   */
  public record TicketTimingView(
      String stageId, String label, String category, Double medianDays, int measured, int current) {}

  /**
   * One person owning one thing, in one capacity.
   *
   * @param ownerId the row, which is what gets removed — not the user id, because one person
   *     can legitimately own the same thing for two teams.
   */
  /**
   * One person on one thing.
   *
   * <p>Lateness is not sent: it depends on today's date, and a cached snapshot can outlive a
   * midnight. The screen works it out from {@code dueDate} and {@code status}.
   *
   * @param ownerId the row, which is what gets changed or removed — not the user id: one person
   *     can be on a thing for two teams.
   */
  public record OwnerView(
      String ownerId,
      String userId,
      String displayName,
      String email,
      String plannedStart,
      String dueDate,
      String status,
      String startedAt,
      String finishedAt,
      boolean cascadeDown) {}

  /**
   * One of the reader's own assignments, for the My work page.
   *
   * @param label "CFX · 128_TGRP…", the module name, or "CFX · 128_TGRP… → part 2".
   * @param subModuleId the sub-module it is on or under; null for a module.
   * @param readiness the sub-module's (or module's) readiness, so progress shows beside dates.
   */
  /**
   * The work log, leave and the project's rules for both.
   *
   * @param seesAllLogs whether {@code logs} is everybody's (people who assign work) or only the
   *     reader's own.
   */
  public record WorkView(
      WorkSettingsView settings,
      List<WorkLogView> logs,
      List<LeaveView> leave,
      boolean seesAllLogs) {}

  /** @param workingDays ISO day numbers, Monday = 1. */
  public record WorkSettingsView(
      boolean hoursRequired,
      java.math.BigDecimal maxHoursPerDay,
      int editWindowDays,
      int quietAfterDays,
      List<Integer> workingDays,
      boolean selfLeave,
      List<String> leaveTypes) {}

  /** @param label "SBC · 128_TGRP" or "SBC · 128_TGRP → part" when on a sub-activity. */
  public record WorkLogView(
      String id,
      String userId,
      String displayName,
      String subModuleId,
      String subActivityId,
      String stepEntryId,
      String stepName,
      String label,
      String workDate,
      java.math.BigDecimal hours,
      String summary,
      String blocker,
      String createdAt,
      String updatedAt,
      boolean mine) {}

  /**
   * @param userId absent for a holiday, which applies to everybody.
   * @param note only sent to the person on leave and to people who assign work.
   */
  public record LeaveView(
      String id,
      String userId,
      String displayName,
      String startDate,
      String endDate,
      String type,
      boolean halfDay,
      String note,
      String createdBy,
      boolean mine) {}

  public record AssignmentView(
      String ownerId,
      String scopeType,
      String scopeId,
      String subModuleId,
      String moduleName,
      String label,
      String team,
      String plannedStart,
      String dueDate,
      String status,
      String startedAt,
      String finishedAt,
      int readiness,
      boolean closed) {}

  /**
   * The owners of one thing, grouped by team.
   *
   * <p>Only groups that have somebody in them are sent. That is what makes "a project with no
   * SME team simply does not show an SME row" true without anything having to decide it: the
   * row exists because somebody is in it, and the pickers that offer teams read the live roles.
   *
   * @param roleId null for the overall owner. The screen puts that group first.
   */
  public record OwnerGroupView(String roleId, String label, List<OwnerView> people) {}

  /**
   * A module, with the counts the landing page and the module screen read.
   *
   * <p>It has an id on the wire now. That is what lets a checklist, a set of owners and a
   * discussion attach to it — none of which can attach to the name it used to be.
   *
   * @param inProd sub-modules on this module with every counted deliverable done. The same
   *     100% the matrix and the FNI gate already agree on, not a second definition of finished.
   */
  public record ModuleView(
      String id,
      String name,
      String description,
      int orderIndex,
      int subModuleCount,
      int inProd,
      int readiness,
      List<OwnerGroupView> owners,
      List<ThreadView> threads) {}

  public record ConfigView(
      List<ColumnView> columns,
      /** The modules as records, with ids. `moduleNames` stays for everything that only wants names. */
      List<ModuleView> modules,
      List<String> moduleNames,
      List<Projects.Stage> stages,
      List<String> owners,
      List<String> linkTypes,
      List<Projects.Environment> environments,
      List<String> phases,
      /** Every process stage, archived ones last. */
      List<ProcessStageView> processStages,
      /** Every ticket stage in board order, archived ones last. */
      List<TicketStageView> ticketStages,
      /** What a delay ticket may give as its cause. Admin-editable. */
      List<String> delayCauses) {}

  /**
   * How long one column takes, measured from the ticks rather than from anybody's estimate.
   *
   * <p>Nulls are meaningful and must not be rendered as zero: a column nobody has finished yet
   * has no median and no mean, and "no answer yet" is a different statement from "takes no time".
   * See {@code io.mtms.domain.Timing} for exactly what is and is not being measured.
   *
   * @param addedDays how much longer this takes than the column before it — the closest thing to
   *     time spent at this stage. Null on the first column, which has nothing to compare against.
   * @param outstanding how many sub-modules are not finished here, and so are not in the figures.
   *     Carried because "4 days, from 2 of 60" means something very different from "4 days".
   */
  public record ColumnTimingView(
      String columnKey,
      String label,
      Double medianDays,
      Double meanDays,
      Double addedDays,
      int measured,
      int outstanding) {}

  /**
   * How long one step takes, from the append-only history rather than from current state.
   *
   * <p>The accurate counterpart to {@link ColumnTimingView}: a cell keeps only its last change,
   * step events are never rewritten. A step ticked, un-ticked and ticked again contributes two
   * durations here and would be one long span there.
   *
   * @param completions how many times it was finished, not how many exist. Two goes count twice,
   *     because hiding the rework hides the reason somebody asked.
   */
  public record StepTimingView(
      String definitionId,
      String name,
      Double medianDays,
      Double meanDays,
      int completions,
      int outstanding) {}
}
