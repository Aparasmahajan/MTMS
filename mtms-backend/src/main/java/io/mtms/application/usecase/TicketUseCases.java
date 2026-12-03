package io.mtms.application.usecase;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.DiscussionRepository;
import io.mtms.application.port.OwnerRepository;
import io.mtms.application.port.ProjectRepository;
import io.mtms.application.port.SubModuleRepository;
import io.mtms.application.port.TicketRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Defects;
import io.mtms.domain.model.Discussions;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Tickets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tickets: raising them, moving them through the project's stages, assigning them, and the
 * stages and delay causes themselves.
 *
 * <p>Who may do what:
 *
 * <ul>
 *   <li><strong>Raise a ticket, comment</strong> — anyone who can see the project.
 *   <li><strong>Move a ticket</strong> — its assignee, or anyone with {@code ticket.manage}.
 *   <li><strong>Assign, set a due date</strong> — {@code ticket.manage}.
 *   <li><strong>Edit the details</strong> (title, type, severity, delay, defect fields) — whoever
 *       raised it, or {@code ticket.manage}.
 *   <li><strong>Stages and delay causes</strong> — {@code project.config}.
 * </ul>
 */
@Service
public class TicketUseCases {

  private static final int MAX_STAGES = 20;

  private final TicketRepository tickets;
  private final DiscussionRepository discussions;
  private final DiscussionUseCases discussionUseCases;
  private final SubModuleRepository subModules;
  private final ProjectRepository projects;
  private final OwnerRepository owners;
  private final AccessRepository access;
  private final NotificationUseCases notifications;
  private final MutationSupport support;
  private final Clock clock;

  @Autowired
  public TicketUseCases(
      TicketRepository tickets,
      DiscussionRepository discussions,
      DiscussionUseCases discussionUseCases,
      SubModuleRepository subModules,
      ProjectRepository projects,
      OwnerRepository owners,
      AccessRepository access,
      NotificationUseCases notifications,
      MutationSupport support) {
    this(tickets, discussions, discussionUseCases, subModules, projects, owners, access,
        notifications, support, Clock.systemDefaultZone());
  }

  public TicketUseCases(
      TicketRepository tickets,
      DiscussionRepository discussions,
      DiscussionUseCases discussionUseCases,
      SubModuleRepository subModules,
      ProjectRepository projects,
      OwnerRepository owners,
      AccessRepository access,
      NotificationUseCases notifications,
      MutationSupport support,
      Clock clock) {
    this.tickets = tickets;
    this.discussions = discussions;
    this.discussionUseCases = discussionUseCases;
    this.subModules = subModules;
    this.projects = projects;
    this.owners = owners;
    this.access = access;
    this.notifications = notifications;
    this.support = support;
    this.clock = clock;
  }

  /** A new ticket, as sent. Everything after {@code body} is optional. */
  public record OpenRequest(
      Scope scopeType,
      UUID scopeId,
      String type,
      String topic,
      String body,
      String severity,
      LocalDate dueDate,
      Integer delayDays,
      String cause,
      String ticketKey,
      String childReqId,
      String phase,
      UUID assigneeId) {}

  /**
   * A change to a ticket's details. A null text field keeps the value; each nullable field has a
   * "present" flag so that sending null clears it.
   */
  public record Details(
      String topic,
      String type,
      String severity,
      boolean severityPresent,
      LocalDate dueDate,
      boolean duePresent,
      Integer delayDays,
      boolean delayPresent,
      String cause,
      boolean causePresent,
      String ticketKey,
      boolean keyPresent,
      String childReqId,
      boolean childPresent,
      String phase,
      boolean phasePresent) {}

  // --- Tickets ---------------------------------------------------------------

  @Transactional
  public UUID open(Actor actor, OpenRequest request) {
    actor.require(PermissionKey.PROJECT_VIEW);
    UUID projectId = actor.projectId();
    List<Tickets.Stage> stages = ensureStages(projectId);
    Tickets.Settings settings = tickets.settings(projectId);
    Tickets.Type type = typeOf(request.type() == null ? "question" : request.type());

    boolean manager = actor.can(PermissionKey.TICKET_MANAGE);
    if (request.assigneeId() != null && !manager) {
      throw ServiceException.forbidden("Only somebody who manages tickets can assign one.");
    }
    if (request.dueDate() != null && !manager) {
      throw ServiceException.forbidden("Only somebody who manages tickets can set a due date.");
    }
    Tenancy.User assignee = request.assigneeId() == null ? null : requireUser(actor, request.assigneeId());
    Fields fields =
        validated(type, request.severity(), request.delayDays(), request.cause(), request.ticketKey(),
            request.childReqId(), request.phase(), settings);

    Discussions.Thread thread =
        discussionUseCases.createThread(actor, request.scopeType(), request.scopeId(), request.topic(), request.body());
    Tickets.Stage first = firstOpenStage(stages);

    Tickets.Ticket ticket =
        new Tickets.Ticket(
            thread.id(), projectId, tickets.nextNumber(projectId), type, first.id(),
            assignee == null ? null : assignee.id(), fields.severity(), request.dueDate(), null,
            fields.delayDays(), fields.cause(), fields.ticketKey(), fields.childReqId(), fields.phase());
    tickets.saveTicket(ticket);
    event(actor, ticket, Tickets.EventKind.CREATED, null, first.id(), "raised as " + type.label().toLowerCase());
    if (assignee != null) {
      event(actor, ticket, Tickets.EventKind.ASSIGN, null, null, "assigned to " + assignee.displayName());
    }

    String label = labelOf(ticket, thread);
    UUID subModuleId = discussionUseCases.subModuleOf(projectId, thread.scopeType(), thread.scopeId());
    if (assignee != null) {
      tell(actor, Set.of(assignee.id()), actor.who() + " assigned you " + label, thread.topic(), ticket);
    }
    if (type == Tickets.Type.DELAY) {
      Set<UUID> working = assigneesOn(projectId, thread);
      tell(
          actor, working,
          "Delay raised on your work: " + label,
          fields.delayDays() + " day" + (fields.delayDays() == 1 ? "" : "s") + ", " + fields.cause() + " — " + thread.topic(),
          ticket);
    }

    support.record(
        actor, projectId, Audit.Scope.MODULE, "TICKET",
        label + " raised — " + type.label() + ": " + thread.topic(), subModuleId,
        thread.scopeType() == Scope.SUB_ACTIVITY ? thread.scopeId() : null);
    support.emit(
        actor, projectId, Audit.DomainEventName.TICKET_OPENED,
        subModuleId == null ? projectId.toString() : subModuleId.toString(),
        Map.of("ticket_id", thread.id().toString(), "type", type.wire(), "number", ticket.number()));
    support.bump(projectId);
    return thread.id();
  }

  @Transactional
  public void move(Actor actor, UUID threadId, UUID stageId) {
    UUID projectId = actor.projectId();
    Discussions.Thread thread = requireThread(projectId, threadId);
    Tickets.Ticket ticket = requireTicket(projectId, threadId);
    if (!actor.can(PermissionKey.TICKET_MANAGE) && !actor.userId().equals(ticket.assigneeId())) {
      throw ServiceException.forbidden(
          "Only the ticket's assignee, or somebody who manages tickets, can move it.");
    }
    Tickets.Stage to = requireStage(projectId, stageId);
    if (to.isArchived()) {
      throw ServiceException.conflict("“" + to.label() + "” has been archived.");
    }
    if (to.id().equals(ticket.stageId())) {
      return;
    }
    Tickets.Stage from =
        ticket.stageId() == null ? null : tickets.findStage(projectId, ticket.stageId()).orElse(null);
    boolean wasClosed = from != null && from.category() == Tickets.Category.CLOSED;
    Instant now = clock.instant();
    Instant resolvedAt =
        to.category() == Tickets.Category.CLOSED ? (wasClosed && ticket.resolvedAt() != null ? ticket.resolvedAt() : now) : null;

    Tickets.Ticket next = ticket.withStage(to.id(), resolvedAt);
    tickets.saveTicket(next);
    String fromLabel = from == null ? "no stage" : from.label();
    event(actor, next, Tickets.EventKind.STAGE, from == null ? null : from.id(), to.id(), fromLabel + " → " + to.label());

    String label = labelOf(next, thread);
    Set<UUID> told = new LinkedHashSet<>();
    if (next.assigneeId() != null) told.add(next.assigneeId());
    if (thread.createdBy() != null) told.add(thread.createdBy());
    tell(actor, told, actor.who() + " moved " + label + " to " + to.label(), thread.topic(), next);

    support.record(
        actor, projectId, Audit.Scope.MODULE, "TICKET", label + " " + fromLabel + " → " + to.label(),
        discussionUseCases.subModuleOf(projectId, thread.scopeType(), thread.scopeId()),
        thread.scopeType() == Scope.SUB_ACTIVITY ? thread.scopeId() : null);
    support.emit(
        actor, projectId, Audit.DomainEventName.TICKET_MOVED, threadId.toString(),
        Map.of("ticket_id", threadId.toString(), "from", fromLabel, "to", to.label()));
    support.bump(projectId);
  }

  /** @param assigneeId null to unassign. */
  @Transactional
  public void assign(Actor actor, UUID threadId, UUID assigneeId) {
    actor.require(PermissionKey.TICKET_MANAGE);
    UUID projectId = actor.projectId();
    Discussions.Thread thread = requireThread(projectId, threadId);
    Tickets.Ticket ticket = requireTicket(projectId, threadId);
    if (Objects.equals(ticket.assigneeId(), assigneeId)) {
      return;
    }
    Tenancy.User assignee = assigneeId == null ? null : requireUser(actor, assigneeId);
    Tickets.Ticket next = ticket.withAssignee(assigneeId);
    tickets.saveTicket(next);
    String what = assignee == null ? "unassigned" : "assigned to " + assignee.displayName();
    event(actor, next, Tickets.EventKind.ASSIGN, null, null, what);

    String label = labelOf(next, thread);
    if (assignee != null) {
      tell(actor, Set.of(assignee.id()), actor.who() + " assigned you " + label, thread.topic(), next);
    }
    if (thread.createdBy() != null && !thread.createdBy().equals(assigneeId)) {
      tell(actor, Set.of(thread.createdBy()), label + " " + what, thread.topic(), next);
    }

    support.record(
        actor, projectId, Audit.Scope.MODULE, "TICKET", label + " " + what,
        discussionUseCases.subModuleOf(projectId, thread.scopeType(), thread.scopeId()),
        thread.scopeType() == Scope.SUB_ACTIVITY ? thread.scopeId() : null);
    support.bump(projectId);
  }

  @Transactional
  public void edit(Actor actor, UUID threadId, Details change) {
    UUID projectId = actor.projectId();
    Discussions.Thread thread = requireThread(projectId, threadId);
    Tickets.Ticket ticket = requireTicket(projectId, threadId);
    boolean manager = actor.can(PermissionKey.TICKET_MANAGE);
    if (!manager && !actor.userId().equals(thread.createdBy())) {
      throw ServiceException.forbidden(
          "Only whoever raised this ticket, or somebody who manages tickets, can change it.");
    }
    if (change.duePresent() && !Objects.equals(change.dueDate(), ticket.dueDate()) && !manager) {
      throw ServiceException.forbidden("Only somebody who manages tickets can set a due date.");
    }

    Tickets.Type type = change.type() == null ? ticket.type() : typeOf(change.type());
    Fields fields =
        validated(
            type,
            change.severityPresent() ? change.severity() : ticket.severity(),
            change.delayPresent() ? change.delayDays() : ticket.delayDays(),
            change.causePresent() ? change.cause() : ticket.cause(),
            change.keyPresent() ? change.ticketKey() : ticket.ticketKey(),
            change.childPresent() ? change.childReqId() : ticket.childReqId(),
            change.phasePresent() ? change.phase() : ticket.phase(),
            tickets.settings(projectId));
    LocalDate due = change.duePresent() ? change.dueDate() : ticket.dueDate();
    Tickets.Ticket next =
        ticket.withDetails(type, fields.severity(), due, fields.delayDays(), fields.cause(),
            fields.ticketKey(), fields.childReqId(), fields.phase());

    String topic = thread.topic();
    if (change.topic() != null) {
      topic = change.topic().trim();
      if (topic.isEmpty()) {
        throw ServiceException.validation("A ticket needs a title.");
      }
      if (topic.length() > 240) {
        throw ServiceException.validation("Keep the title under 240 characters.");
      }
    }

    List<String> what = new ArrayList<>();
    if (!topic.equals(thread.topic())) what.add("title “" + topic + "”");
    if (next.type() != ticket.type()) what.add("type " + ticket.type().label() + " → " + next.type().label());
    if (!Objects.equals(next.severity(), ticket.severity())) what.add("severity " + orNone(next.severity()));
    if (!Objects.equals(next.dueDate(), ticket.dueDate())) what.add("due " + (next.dueDate() == null ? "cleared" : next.dueDate()));
    if (!Objects.equals(next.delayDays(), ticket.delayDays())) what.add("delay " + orNone(next.delayDays()) + " days");
    if (!Objects.equals(next.cause(), ticket.cause())) what.add("cause " + orNone(next.cause()));
    if (!Objects.equals(next.ticketKey(), ticket.ticketKey())) what.add("key " + orNone(next.ticketKey()));
    if (!Objects.equals(next.childReqId(), ticket.childReqId())) what.add("CHILD_REQ_ID " + orNone(next.childReqId()));
    if (!Objects.equals(next.phase(), ticket.phase())) what.add("phase " + orNone(next.phase()));
    if (what.isEmpty()) {
      return;
    }

    if (!topic.equals(thread.topic())) {
      discussions.updateTopic(threadId, topic);
    }
    tickets.saveTicket(next);
    String summary = String.join(", ", what);
    event(actor, next, Tickets.EventKind.EDIT, null, null, abbreviate(summary, 300));
    support.record(
        actor, projectId, Audit.Scope.MODULE, "TICKET", "#" + next.number() + " " + summary,
        discussionUseCases.subModuleOf(projectId, thread.scopeType(), thread.scopeId()),
        thread.scopeType() == Scope.SUB_ACTIVITY ? thread.scopeId() : null);
    support.bump(projectId);
  }

  // --- Stages and settings -----------------------------------------------------

  /** The project's stages, creating the defaults first if it has none. */
  @Transactional
  public List<Tickets.Stage> ensureStages(UUID projectId) {
    List<Tickets.Stage> stages = tickets.stages(projectId);
    if (!stages.isEmpty()) {
      return stages;
    }
    List<Tickets.Stage> defaults = Tickets.defaultStages(projectId, clock.instant());
    defaults.forEach(tickets::insertStage);
    return defaults;
  }

  @Transactional
  public UUID addStage(Actor actor, String label, String category) {
    actor.require(PermissionKey.PROJECT_CONFIG);
    UUID projectId = actor.projectId();
    List<Tickets.Stage> stages = ensureStages(projectId);
    String clean = cleanLabel(label);
    requireUniqueLabel(stages, clean, null);
    if (stages.stream().filter(stage -> !stage.isArchived()).count() >= MAX_STAGES) {
      throw ServiceException.validation("A project can have at most " + MAX_STAGES + " ticket stages.");
    }
    int order = stages.stream().mapToInt(Tickets.Stage::orderIndex).max().orElse(-1) + 1;
    UUID id = UUID.randomUUID();
    tickets.insertStage(
        new Tickets.Stage(id, projectId, clean, categoryOf(category), order, null, clock.instant()));
    support.recordProjectChange(actor, projectId, "TICKET", "added ticket stage “" + clean + "”");
    support.bump(projectId);
    return id;
  }

  /** @param archived null keeps; true hides it from the board; false brings it back at the end. */
  @Transactional
  public void updateStage(Actor actor, UUID stageId, String label, String category, Boolean archived) {
    actor.require(PermissionKey.PROJECT_CONFIG);
    UUID projectId = actor.projectId();
    List<Tickets.Stage> stages = ensureStages(projectId);
    Tickets.Stage stage = requireStage(projectId, stageId);
    String nextLabel = label == null ? stage.label() : cleanLabel(label);
    requireUniqueLabel(stages, nextLabel, stage.id());
    Tickets.Category nextCategory = category == null ? stage.category() : categoryOf(category);
    Tickets.Stage next = stage.edited(nextLabel, nextCategory);
    if (archived != null && archived != stage.isArchived()) {
      next =
          archived
              ? next.archived(clock.instant())
              : next.archived(null).at(stages.stream().mapToInt(Tickets.Stage::orderIndex).max().orElse(-1) + 1);
    }
    if (next.equals(stage)) {
      return;
    }
    Tickets.Stage candidate = next;
    boolean openRemains =
        stages.stream()
            .map(existing -> existing.id().equals(candidate.id()) ? candidate : existing)
            .anyMatch(existing -> !existing.isArchived() && existing.category() == Tickets.Category.OPEN);
    if (!openRemains) {
      throw ServiceException.validation(
          "Keep at least one open stage: new tickets start there.");
    }
    tickets.updateStage(next);
    List<String> what = new ArrayList<>();
    if (!nextLabel.equals(stage.label())) what.add("renamed “" + stage.label() + "” to “" + nextLabel + "”");
    if (nextCategory != stage.category()) what.add("“" + nextLabel + "” is now " + nextCategory.wire());
    if (archived != null && archived != stage.isArchived()) what.add((archived ? "archived" : "restored") + " “" + nextLabel + "”");
    support.recordProjectChange(actor, projectId, "TICKET", "ticket stages: " + String.join("; ", what));
    support.bump(projectId);
  }

  @Transactional
  public void reorderStages(Actor actor, List<UUID> order) {
    actor.require(PermissionKey.PROJECT_CONFIG);
    UUID projectId = actor.projectId();
    List<Tickets.Stage> active =
        ensureStages(projectId).stream().filter(stage -> !stage.isArchived()).toList();
    Set<UUID> ids = active.stream().map(Tickets.Stage::id).collect(Collectors.toSet());
    if (order == null || order.size() != ids.size() || !new HashSet<>(order).equals(ids)) {
      throw ServiceException.validation("Send every active ticket stage exactly once, in the new order.");
    }
    for (int i = 0; i < order.size(); i++) {
      UUID id = order.get(i);
      int index = i;
      active.stream()
          .filter(stage -> stage.id().equals(id) && stage.orderIndex() != index)
          .findFirst()
          .ifPresent(stage -> tickets.updateStage(stage.at(index)));
    }
    support.recordProjectChange(actor, projectId, "TICKET", "reordered ticket stages");
    support.bump(projectId);
  }

  @Transactional
  public void updateDelayCauses(Actor actor, List<String> causes) {
    actor.require(PermissionKey.PROJECT_CONFIG);
    UUID projectId = actor.projectId();
    LinkedHashSet<String> clean = new LinkedHashSet<>();
    for (String cause : causes == null ? List.<String>of() : causes) {
      String value = cause == null ? "" : cause.trim().replaceAll("\\s+", " ");
      if (value.isEmpty()) continue;
      if (value.length() > 80) {
        throw ServiceException.validation("Keep each delay cause under 80 characters.");
      }
      clean.add(value);
    }
    if (clean.isEmpty()) {
      throw ServiceException.validation("Keep at least one delay cause.");
    }
    if (clean.size() > 30) {
      throw ServiceException.validation("At most 30 delay causes.");
    }
    tickets.saveSettings(new Tickets.Settings(projectId, List.copyOf(clean)), actor.who());
    support.recordProjectChange(actor, projectId, "TICKET", "delay causes: " + String.join(", ", clean));
    support.bump(projectId);
  }

  // --- Rules -----------------------------------------------------------------

  private record Fields(
      String severity, Integer delayDays, String cause, String ticketKey, String childReqId, String phase) {}

  private static Fields validated(
      Tickets.Type type,
      String severity,
      Integer delayDays,
      String cause,
      String ticketKey,
      String childReqId,
      String phase,
      Tickets.Settings settings) {

    String cleanSeverity = blankToNull(severity);
    if (cleanSeverity != null) {
      try {
        cleanSeverity = Defects.Severity.fromWire(cleanSeverity).wire();
      } catch (IllegalArgumentException e) {
        throw ServiceException.validation("A severity is \"High\", \"Med\" or \"Low\".");
      }
    }

    Integer days = null;
    String cleanCause = null;
    if (type == Tickets.Type.DELAY) {
      if (delayDays == null) {
        throw ServiceException.validation("Say how many days this delay costs.");
      }
      if (delayDays < 0 || delayDays > 3650) {
        throw ServiceException.validation("A delay is between 0 and 3650 days.");
      }
      days = delayDays;
      cleanCause = blankToNull(cause);
      if (cleanCause == null || !settings.delayCauses().contains(cleanCause)) {
        throw ServiceException.validation(
            "Choose one of this project's delay causes: " + String.join(", ", settings.delayCauses()) + ".");
      }
    }

    String key = null;
    String child = null;
    String cleanPhase = null;
    if (type == Tickets.Type.DEFECT) {
      if (cleanSeverity == null) {
        throw ServiceException.validation("A defect needs a severity.");
      }
      cleanPhase = blankToNull(phase);
      if (cleanPhase == null) {
        throw ServiceException.validation("Say where the defect was found.");
      }
      try {
        cleanPhase = Defects.Phase.fromWire(cleanPhase).wire();
      } catch (IllegalArgumentException e) {
        throw ServiceException.validation(
            "A defect is found in \"Staging test\", \"Preprod test\" or \"Prod deployment\".");
      }
      key = blankToNull(ticketKey);
      if (key != null && key.length() > 40) {
        throw ServiceException.validation("Keep the ticket key under 40 characters.");
      }
      child = blankToNull(childReqId);
      if (child != null && !child.matches("\\d{1,20}")) {
        throw ServiceException.validation("CHILD_REQ_ID is a number.");
      }
    }
    return new Fields(cleanSeverity, days, cleanCause, key, child, cleanPhase);
  }

  private static Tickets.Stage firstOpenStage(List<Tickets.Stage> stages) {
    return stages.stream()
        .filter(stage -> !stage.isArchived() && stage.category() == Tickets.Category.OPEN)
        .min((a, b) -> Integer.compare(a.orderIndex(), b.orderIndex()))
        .or(() -> stages.stream().filter(stage -> !stage.isArchived()).findFirst())
        .orElseThrow(() -> ServiceException.conflict("This project has no ticket stage to start in."));
  }

  /** People assigned to the work a ticket is about: its sub-module, sub-activities and module. */
  private Set<UUID> assigneesOn(UUID projectId, Discussions.Thread thread) {
    Set<UUID> scopes = new HashSet<>();
    scopes.add(thread.scopeId());
    UUID subModuleId = discussionUseCases.subModuleOf(projectId, thread.scopeType(), thread.scopeId());
    if (subModuleId != null) {
      scopes.add(subModuleId);
      subModules.subActivities(subModuleId).forEach(sub -> scopes.add(sub.id()));
      subModules.find(projectId, subModuleId)
          .flatMap(sm -> projects.config(projectId).moduleNamed(sm.moduleName()))
          .map(Modules.Module::id)
          .ifPresent(scopes::add);
    }
    return owners.load(projectId).stream()
        .filter(owner -> scopes.contains(owner.scopeId()))
        .map(io.mtms.domain.model.Owners.Owner::userId)
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  private void tell(Actor actor, Set<UUID> recipients, String title, String body, Tickets.Ticket ticket) {
    Set<UUID> others =
        recipients.stream().filter(id -> !id.equals(actor.userId())).collect(Collectors.toSet());
    if (others.isEmpty()) {
      return;
    }
    notifications.notify(
        actor, others, Notifications.Kind.TICKET, title, abbreviate(body, 200),
        "/tickets?ticket=" + ticket.threadId());
  }

  private void event(
      Actor actor, Tickets.Ticket ticket, Tickets.EventKind kind, UUID from, UUID to, String what) {
    tickets.insertEvent(
        new Tickets.Event(
            UUID.randomUUID(), ticket.projectId(), ticket.threadId(), kind, from, to, what,
            actor.who(), clock.instant()));
  }

  private Discussions.Thread requireThread(UUID projectId, UUID threadId) {
    Discussions.Thread thread =
        discussions
            .thread(projectId, threadId)
            .orElseThrow(() -> ServiceException.notFound("That ticket is not in this project."));
    if (thread.isArchived()) {
      throw ServiceException.conflict("That ticket has been archived.");
    }
    return thread;
  }

  private Tickets.Ticket requireTicket(UUID projectId, UUID threadId) {
    Tickets.Ticket ticket =
        tickets
            .find(projectId, threadId)
            .orElseThrow(() -> ServiceException.notFound("That ticket is not in this project."));
    if (ticket.number() == 0 || ticket.stageId() == null) {
      // A topic raised before tickets existed, or through the old route: number it and give it
      // a stage the first time anybody touches it.
      List<Tickets.Stage> stages = ensureStages(projectId);
      ticket =
          new Tickets.Ticket(
              ticket.threadId(), projectId,
              ticket.number() == 0 ? tickets.nextNumber(projectId) : ticket.number(),
              ticket.type(), ticket.stageId() == null ? firstOpenStage(stages).id() : ticket.stageId(),
              ticket.assigneeId(), ticket.severity(), ticket.dueDate(), ticket.resolvedAt(),
              ticket.delayDays(), ticket.cause(), ticket.ticketKey(), ticket.childReqId(), ticket.phase());
      tickets.saveTicket(ticket);
    }
    return ticket;
  }

  private Tickets.Stage requireStage(UUID projectId, UUID stageId) {
    if (stageId == null) {
      throw ServiceException.validation("Say which stage.");
    }
    return tickets
        .findStage(projectId, stageId)
        .orElseThrow(() -> ServiceException.notFound("That stage is not in this project."));
  }

  private Tenancy.User requireUser(Actor actor, UUID userId) {
    Tenancy.User user =
        access.findUser(actor.tenantId(), userId)
            .orElseThrow(() -> ServiceException.notFound("That person is not in this organisation."));
    if (user.status() == Tenancy.UserStatus.DEACTIVATED) {
      throw ServiceException.validation(user.displayName() + " is deactivated.");
    }
    return user;
  }

  private static String labelOf(Tickets.Ticket ticket, Discussions.Thread thread) {
    return "#" + ticket.number();
  }

  private static Tickets.Type typeOf(String wire) {
    try {
      return Tickets.Type.fromWire(wire);
    } catch (IllegalArgumentException e) {
      throw ServiceException.validation("A ticket is a question, issue, delay, redesign or defect.");
    }
  }

  private static Tickets.Category categoryOf(String wire) {
    try {
      return Tickets.Category.fromWire(wire == null ? "active" : wire);
    } catch (IllegalArgumentException e) {
      throw ServiceException.validation("A stage is open, active or closed.");
    }
  }

  private static String cleanLabel(String label) {
    String clean = label == null ? "" : label.trim().replaceAll("\\s+", " ");
    if (clean.isEmpty()) {
      throw ServiceException.validation("A stage needs a name.");
    }
    if (clean.length() > 60) {
      throw ServiceException.validation("Keep the stage name under 60 characters.");
    }
    return clean;
  }

  private static void requireUniqueLabel(List<Tickets.Stage> stages, String label, UUID except) {
    if (stages.stream().anyMatch(stage -> !stage.id().equals(except) && stage.label().equalsIgnoreCase(label))) {
      throw ServiceException.conflict("There is already a stage called “" + label + "”.");
    }
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private static String orNone(Object value) {
    return value == null ? "none" : value.toString();
  }

  private static String abbreviate(String text, int max) {
    if (text == null) return "";
    return text.length() <= max ? text : text.substring(0, max - 1) + "…";
  }
}
