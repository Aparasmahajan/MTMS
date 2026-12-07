package io.mtms.application.usecase;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.ProjectRepository;
import io.mtms.application.port.RequestRepository;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Requests;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.view.RequestView;
import java.time.Instant;
import java.time.LocalDate;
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
 * Requests from the organisation to a project's admins: release somebody, give somebody work, or
 * a note. Tracked, with a status and replies. Nothing here changes anybody's access or work — the
 * project admin does that as they would anyway, and marks the request done.
 *
 * <ul>
 *   <li><strong>Raise</strong>: {@code org.request} held organisation-wide (an Org admin or an
 *       Admin), or the super admin.
 *   <li><strong>Answer</strong> (accept, decline, done): whoever manages people on that project,
 *       {@code assignment.manage} or {@code project.members.manage} there.
 *   <li><strong>Reply</strong>: the raiser, the project's managers, and anyone overseeing the
 *       organisation.
 *   <li><strong>See</strong>: overseers see every request; a project's managers see that
 *       project's.
 * </ul>
 */
@Service
public class RequestUseCases {

  private static final int MAX_TEXT = 2000;

  private static final Set<PermissionKey> MANAGES =
      EnumSet.of(PermissionKey.ASSIGNMENT_MANAGE, PermissionKey.PROJECT_MEMBERS_MANAGE);

  private final RequestRepository requests;
  private final AccessRepository access;
  private final ProjectRepository projects;
  private final NotificationUseCases notifications;

  public RequestUseCases(
      RequestRepository requests,
      AccessRepository access,
      ProjectRepository projects,
      NotificationUseCases notifications) {
    this.requests = requests;
    this.access = access;
    this.projects = projects;
    this.notifications = notifications;
  }

  // ---------------------------------------------------------------------------
  // Reading
  // ---------------------------------------------------------------------------

  /** Every request in the organisation, for the Organisation screen. */
  @Transactional(readOnly = true)
  public List<RequestView> forOrganisation(Actor actor) {
    if (!oversees(actor)) {
      throw ServiceException.forbidden(PermissionKey.ORG_MONITOR.organisationDeniedReason());
    }
    return views(actor, requests.byTenant(actor.tenantId()));
  }

  /** The open project's requests, for its admins. */
  @Transactional(readOnly = true)
  public List<RequestView> forProject(Actor actor) {
    if (!managesOpenProject(actor) && !oversees(actor)) {
      throw ServiceException.forbidden(PermissionKey.ASSIGNMENT_MANAGE.deniedReason());
    }
    return views(actor, requests.byProject(actor.tenantId(), actor.projectId()));
  }

  /** Open or accepted on the open project, for the Admin menu's badge. Zero for anyone else. */
  public int openForBadge(Actor actor) {
    return managesOpenProject(actor) ? requests.openOn(actor.tenantId(), actor.projectId()) : 0;
  }

  // ---------------------------------------------------------------------------
  // Raising, answering, replying
  // ---------------------------------------------------------------------------

  @Transactional
  public UUID raise(
      Actor actor,
      UUID projectId,
      String rawKind,
      UUID subjectUserId,
      String rawNote,
      LocalDate dueDate) {

    if (!actor.isSuperAdmin()
        && !orgWide(actor.tenantId(), actor.userId()).contains(PermissionKey.ORG_REQUEST)) {
      throw ServiceException.forbidden(PermissionKey.ORG_REQUEST.organisationDeniedReason());
    }
    Projects.Project project =
        projects
            .findById(actor.tenantId(), projectId)
            .orElseThrow(() -> ServiceException.notFound("That project does not exist."));
    Requests.Kind kind =
        Requests.Kind.fromWire(rawKind)
            .orElseThrow(() -> ServiceException.validation("A request is a release, an assign or a note."));
    String note = text(rawNote, "Say what you are asking for.");

    UUID subject = null;
    if (kind.namesPerson()) {
      if (subjectUserId == null) {
        throw ServiceException.validation("Pick the person this request is about.");
      }
      Tenancy.User person =
          access
              .findUser(actor.tenantId(), subjectUserId)
              .orElseThrow(() -> ServiceException.notFound("That person is not in this organisation."));
      if (person.status() == Tenancy.UserStatus.DEACTIVATED) {
        throw ServiceException.validation(person.displayName() + " has been removed from the organisation.");
      }
      subject = person.id();
    }

    Instant now = Instant.now();
    Requests.Request request =
        new Requests.Request(
            UUID.randomUUID(), actor.tenantId(), project.id(), kind, subject, note, dueDate,
            Requests.Status.OPEN, actor.userId(), actor.who(), now, null, null);
    requests.insert(request);

    notifications.notify(
        on(actor, project.id()),
        managersOf(actor.tenantId(), project.id()),
        Notifications.Kind.REQUEST,
        actor.who() + " sent " + project.key() + " a request",
        summary(request),
        "/requests");
    return request.id();
  }

  @Transactional
  public void move(Actor actor, UUID requestId, String rawStatus) {
    Requests.Request request = find(actor, requestId);
    if (!holdsOn(actor, request.projectId()).stream().anyMatch(MANAGES::contains)) {
      throw ServiceException.forbidden(
          "Only somebody who manages people on that project can answer its requests.");
    }
    Requests.Status next =
        Requests.Status.fromWire(rawStatus)
            .orElseThrow(() -> ServiceException.validation("Unknown status."));
    if (!request.status().next().contains(next)) {
      throw ServiceException.validation(
          "A request that is " + request.status().wire() + " cannot become " + next.wire() + ".");
    }
    requests.updateStatus(request.id(), next, actor.who(), Instant.now());

    String key = projectKey(actor.tenantId(), request.projectId());
    notifications.notify(
        on(actor, request.projectId()),
        request.raisedById() == null ? List.of() : List.of(request.raisedById()),
        Notifications.Kind.REQUEST,
        actor.who() + " marked your request to " + key + " " + next.wire(),
        summary(request),
        "/organisation?tab=requests");
  }

  @Transactional
  public void reply(Actor actor, UUID requestId, String rawBody) {
    Requests.Request request = find(actor, requestId);
    if (!mayReply(actor, request)) {
      throw ServiceException.forbidden("You cannot reply to that request.");
    }
    String body = text(rawBody, "Write a reply.");
    requests.insertComment(
        new Requests.Comment(
            UUID.randomUUID(), request.id(), actor.userId(), actor.who(), body, Instant.now()));

    Set<UUID> to = new LinkedHashSet<>(managersOf(actor.tenantId(), request.projectId()));
    if (request.raisedById() != null) {
      to.add(request.raisedById());
    }
    String key = projectKey(actor.tenantId(), request.projectId());
    notifications.notify(
        on(actor, request.projectId()),
        to,
        Notifications.Kind.REQUEST,
        actor.who() + " replied on a request to " + key,
        body.length() > 200 ? body.substring(0, 200) + "…" : body,
        "/requests");
  }

  // ---------------------------------------------------------------------------

  private Requests.Request find(Actor actor, UUID requestId) {
    Requests.Request request =
        requests
            .find(actor.tenantId(), requestId)
            .orElseThrow(() -> ServiceException.notFound("That request does not exist."));
    // Somebody who cannot see a request is told it does not exist, not that it is not theirs.
    if (!oversees(actor)
        && !holdsOn(actor, request.projectId()).stream().anyMatch(MANAGES::contains)
        && !actor.userId().equals(request.raisedById())) {
      throw ServiceException.notFound("That request does not exist.");
    }
    return request;
  }

  private boolean mayReply(Actor actor, Requests.Request request) {
    return actor.userId().equals(request.raisedById())
        || oversees(actor)
        || holdsOn(actor, request.projectId()).stream().anyMatch(MANAGES::contains);
  }

  private List<RequestView> views(Actor actor, List<Requests.Request> list) {
    Map<UUID, String> keys = new HashMap<>();
    projects.findAllByTenant(actor.tenantId()).forEach(project -> keys.put(project.id(), project.key()));
    Map<UUID, Tenancy.User> users = new HashMap<>();
    access.findUsers(actor.tenantId()).forEach(user -> users.put(user.id(), user));
    Map<UUID, List<Requests.Comment>> comments =
        requests.comments(list.stream().map(Requests.Request::id).toList()).stream()
            .collect(Collectors.groupingBy(Requests.Comment::requestId));
    boolean oversees = oversees(actor);
    Map<UUID, Boolean> manages = new HashMap<>();

    return list.stream()
        .map(
            request -> {
              boolean answers =
                  manages.computeIfAbsent(
                      request.projectId(),
                      project -> holdsOn(actor, project).stream().anyMatch(MANAGES::contains));
              Tenancy.User subject =
                  request.subjectUserId() == null ? null : users.get(request.subjectUserId());
              return new RequestView(
                  request.id().toString(),
                  request.projectId().toString(),
                  keys.getOrDefault(request.projectId(), "—"),
                  request.kind().wire(),
                  request.subjectUserId() == null ? null : request.subjectUserId().toString(),
                  subject == null ? null : subject.displayName(),
                  subject == null ? null : subject.email(),
                  request.note(),
                  request.dueDate() == null ? null : request.dueDate().toString(),
                  request.status().wire(),
                  request.raisedBy(),
                  request.raisedAt().toString(),
                  request.statusBy(),
                  request.statusAt() == null ? null : request.statusAt().toString(),
                  comments.getOrDefault(request.id(), List.of()).stream()
                      .map(
                          comment ->
                              new RequestView.CommentView(
                                  comment.author(), comment.body(), comment.createdAt().toString()))
                      .toList(),
                  answers
                      ? request.status().next().stream()
                          .sorted()
                          .map(Requests.Status::wire)
                          .toList()
                      : List.of(),
                  answers || oversees || actor.userId().equals(request.raisedById()));
            })
        .toList();
  }

  /** Whether the reader holds {@code org.monitor} organisation-wide, or is the super admin. */
  private boolean oversees(Actor actor) {
    return actor.isSuperAdmin()
        || orgWide(actor.tenantId(), actor.userId()).contains(PermissionKey.ORG_MONITOR);
  }

  private boolean managesOpenProject(Actor actor) {
    return actor.can(PermissionKey.ASSIGNMENT_MANAGE)
        || actor.can(PermissionKey.PROJECT_MEMBERS_MANAGE);
  }

  /** What somebody holds on one project: their organisation-wide roles plus their roles there. */
  private Set<PermissionKey> holdsOn(Actor actor, UUID projectId) {
    Set<PermissionKey> held = EnumSet.noneOf(PermissionKey.class);
    access.membershipsOf(actor.userId()).stream()
        .filter(m -> m.tenantId().equals(actor.tenantId()))
        .filter(m -> m.projectId() == null || m.projectId().equals(projectId))
        .map(m -> access.role(actor.tenantId(), m.roleId()))
        .flatMap(Optional::stream)
        .forEach(role -> held.addAll(role.permissions()));
    return held;
  }

  private Set<PermissionKey> orgWide(UUID tenantId, UUID userId) {
    Set<PermissionKey> held = EnumSet.noneOf(PermissionKey.class);
    access.membershipsOf(userId).stream()
        .filter(m -> m.tenantId().equals(tenantId) && m.projectId() == null)
        .map(m -> access.role(tenantId, m.roleId()))
        .flatMap(Optional::stream)
        .forEach(role -> held.addAll(role.permissions()));
    return held;
  }

  /**
   * Who a request is for: whoever manages people on that project by a role there. Only when the
   * project has nobody like that does it go to those who manage people everywhere (Org admins,
   * Admins), so they are not told about every request in the organisation.
   */
  private Set<UUID> managersOf(UUID tenantId, UUID projectId) {
    Map<UUID, Tenancy.Role> roles = new HashMap<>();
    access.roles(tenantId).forEach(role -> roles.put(role.id(), role));
    List<Tenancy.Membership> managing =
        access.memberships(tenantId).stream()
            .filter(m -> m.projectId() == null || m.projectId().equals(projectId))
            .filter(
                m ->
                    roles.containsKey(m.roleId())
                        && roles.get(m.roleId()).permissions().stream().anyMatch(MANAGES::contains))
            .toList();
    Set<UUID> onProject =
        managing.stream()
            .filter(m -> m.projectId() != null)
            .map(Tenancy.Membership::userId)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    return onProject.isEmpty()
        ? managing.stream()
            .map(Tenancy.Membership::userId)
            .collect(Collectors.toCollection(LinkedHashSet::new))
        : onProject;
  }

  /**
   * The actor, pointed at the request's project, so a notification opens that project. Never
   * used for a permission check.
   */
  private Actor on(Actor actor, UUID projectId) {
    if (projectId.equals(actor.projectId())) {
      return actor;
    }
    return new Actor(
        actor.userId(), actor.tenantId(), actor.displayName(), actor.email(), actor.isSuperAdmin(),
        projectId, actor.permissions(), actor.roleKeys());
  }

  private String projectKey(UUID tenantId, UUID projectId) {
    return projects.findById(tenantId, projectId).map(Projects.Project::key).orElse("a project");
  }

  private String summary(Requests.Request request) {
    String who =
        request.subjectUserId() == null
            ? ""
            : access
                .findUser(request.tenantId(), request.subjectUserId())
                .map(Tenancy.User::displayName)
                .orElse("somebody");
    String head =
        switch (request.kind()) {
          case RELEASE -> "Release " + who + ". ";
          case ASSIGN -> "Give " + who + " work. ";
          case NOTE -> "";
        };
    String text = head + request.note();
    return text.length() > 300 ? text.substring(0, 300) + "…" : text;
  }

  private static String text(String raw, String whenEmpty) {
    String value = raw == null ? "" : raw.trim();
    if (value.isEmpty()) {
      throw ServiceException.validation(whenEmpty);
    }
    if (value.length() > MAX_TEXT) {
      throw ServiceException.validation("At most " + MAX_TEXT + " characters.");
    }
    return value;
  }
}
