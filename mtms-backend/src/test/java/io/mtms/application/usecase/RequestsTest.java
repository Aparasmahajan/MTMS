package io.mtms.application.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.application.Actor;
import io.mtms.application.ActorFactory;
import io.mtms.application.ServiceException;
import io.mtms.domain.Permissions;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.view.RequestView;
import io.mtms.infrastructure.notify.LoggingNotifier;
import io.mtms.infrastructure.persistence.memory.InMemoryAccessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryDatabase;
import io.mtms.infrastructure.persistence.memory.InMemoryDiscussionRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryNotificationRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryOwnerRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProjectRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryRequestRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryStepRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryWorkRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Requests from the organisation to a project's admins (Phase 5, step 4): who may raise, answer
 * and reply, the order a request moves in, and who hears about it.
 */
@DisplayName("requests to a project")
class RequestsTest {

  private InMemoryDatabase db;
  private InMemoryAccessRepository access;
  private InMemoryNotificationRepository inbox;
  private InMemoryRequestRepository store;
  private ActorFactory actors;
  private RequestUseCases requests;

  private final UUID acme = UUID.randomUUID();
  private final UUID alpha = UUID.randomUUID();
  private final UUID beta = UUID.randomUUID();
  private final Map<String, UUID> roles = new HashMap<>();
  private UUID olga;
  private UUID pam;
  private UUID dev;
  private UUID bob;

  @BeforeEach
  void setUp() {
    db = new InMemoryDatabase();
    access = new InMemoryAccessRepository(db);
    inbox = new InMemoryNotificationRepository(db);
    store = new InMemoryRequestRepository(db);
    InMemoryProjectRepository projects =
        new InMemoryProjectRepository(
            db,
            new InMemoryStepRepository(db),
            new InMemoryOwnerRepository(db),
            new InMemoryDiscussionRepository(db),
            new InMemoryWorkRepository(db));
    actors = new ActorFactory(access, projects);
    requests =
        new RequestUseCases(
            store, access, projects, new NotificationUseCases(inbox, access, new LoggingNotifier()),
            new AllocationUseCases(
                new io.mtms.infrastructure.persistence.memory.InMemoryAllocationRepository(db),
                access,
                projects,
                new MutationSupport(
                    new io.mtms.infrastructure.persistence.memory.InMemorySupportRepositories.AuditEntries(db),
                    new io.mtms.infrastructure.persistence.memory.InMemorySupportRepositories.Outbox(db),
                    projects)));

    access.insertTenant(
        new Tenancy.Tenant(acme, "Acme", "acme", Tenancy.TenantStatus.ACTIVE, Instant.now()));
    projects.insert(new Projects.Project(alpha, acme, "ALPHA", "Alpha", "", true, false, Instant.now()));
    projects.insert(new Projects.Project(beta, acme, "BETA", "Beta", "", true, false, Instant.now()));
    for (Permissions.SeededRole seeded : Permissions.SEEDED_ROLES) {
      UUID id = UUID.randomUUID();
      roles.put(seeded.key(), id);
      access.insertRole(
          new Tenancy.Role(id, acme, seeded.key(), seeded.name(), "", "", true, seeded.permissions()));
    }

    olga = seat("olga@acme.io", "Olga");
    pam = seat("pam@acme.io", "Pam");
    dev = seat("dev@acme.io", "Dev");
    bob = seat("bob@acme.io", "Bob");
    grant(olga, null, "orgadmin");
    grant(pam, alpha, "subadmin");
    grant(dev, alpha, "dev");
    grant(dev, beta, "dev");
    grant(bob, beta, "subadmin");
  }

  private UUID seat(String email, String name) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(
                id, acme, email, name, false, Tenancy.UserStatus.ACTIVE, null, Instant.now()),
            "",
            null,
            null));
    return id;
  }

  private void grant(UUID userId, UUID project, String role) {
    access.insertMembership(
        new Tenancy.Membership(UUID.randomUUID(), acme, userId, project, roles.get(role), Instant.now()));
  }

  private Actor as(UUID userId, UUID project) {
    return actors.build(userId, acme, project);
  }

  private List<Notifications.Notification> inboxOf(UUID userId) {
    return inbox.inbox(acme, userId, 50).stream()
        .filter(n -> n.kind() == Notifications.Kind.REQUEST)
        .toList();
  }

  private UUID releaseDevFromAlpha() {
    return requests.raise(
        as(olga, alpha), alpha, "release", dev, "Beta needs Dev from Monday.", LocalDate.of(2026, 12, 14));
  }

  @Test
  @DisplayName("an Org admin raises one; the project's admin hears, the other project's does not")
  void raise() {
    releaseDevFromAlpha();

    assertEquals(1, inboxOf(pam).size());
    assertEquals("/requests", inboxOf(pam).get(0).link());
    assertTrue(inboxOf(pam).get(0).body().startsWith("Release Dev."));
    assertTrue(inboxOf(bob).isEmpty());
    assertTrue(inboxOf(dev).isEmpty());

    List<RequestView> onAlpha = requests.forProject(as(pam, alpha));
    assertEquals(1, onAlpha.size());
    RequestView view = onAlpha.get(0);
    assertEquals("open", view.status());
    assertEquals("ALPHA", view.projectKey());
    assertEquals("Dev", view.subjectName());
    assertEquals("dev@acme.io", view.subjectEmail());
    assertEquals("Olga", view.raisedBy());
    assertEquals(List.of("accepted", "declined"), view.next());
    assertEquals(1, requests.openForBadge(as(pam, alpha)));

    assertTrue(requests.forProject(as(bob, beta)).isEmpty());
    assertEquals(1, requests.forOrganisation(as(olga, beta)).size());
  }

  @Test
  @DisplayName("only somebody holding org.request across the organisation may raise one")
  void whoRaises() {
    assertThrows(
        ServiceException.class,
        () -> requests.raise(as(pam, alpha), alpha, "note", null, "Hello", null));
    assertThrows(
        ServiceException.class,
        () -> requests.raise(as(dev, alpha), alpha, "note", null, "Hello", null));
    assertThrows(ServiceException.class, () -> requests.forOrganisation(as(pam, alpha)));
    assertThrows(ServiceException.class, () -> requests.forProject(as(dev, alpha)));
  }

  @Test
  @DisplayName("release and assign name a person; a note need not")
  void validation() {
    Actor olgaOnAlpha = as(olga, alpha);
    assertThrows(
        ServiceException.class, () -> requests.raise(olgaOnAlpha, alpha, "release", null, "x", null));
    assertThrows(
        ServiceException.class, () -> requests.raise(olgaOnAlpha, alpha, "promote", null, "x", null));
    assertThrows(
        ServiceException.class, () -> requests.raise(olgaOnAlpha, alpha, "note", null, "  ", null));
    UUID id = requests.raise(olgaOnAlpha, alpha, "note", null, "Plan for January?", null);
    assertEquals(null, store.find(acme, id).orElseThrow().subjectUserId());
  }

  @Test
  @DisplayName("open, accepted, done; stamped; the raiser hears; nothing skips a step")
  void lifecycle() {
    UUID id = releaseDevFromAlpha();
    Actor pamOnAlpha = as(pam, alpha);

    assertThrows(ServiceException.class, () -> requests.move(pamOnAlpha, id, "done"));
    requests.move(pamOnAlpha, id, "accepted");
    assertEquals("Pam", store.find(acme, id).orElseThrow().statusBy());
    assertEquals(1, inboxOf(olga).size());
    assertEquals("/organisation?tab=requests", inboxOf(olga).get(0).link());

    requests.move(pamOnAlpha, id, "done");
    assertEquals("done", requests.forProject(pamOnAlpha).get(0).status());
    assertTrue(requests.forProject(pamOnAlpha).get(0).next().isEmpty());
    assertEquals(0, requests.openForBadge(pamOnAlpha));
    assertThrows(ServiceException.class, () -> requests.move(pamOnAlpha, id, "declined"));
  }

  @Test
  @DisplayName("another project's admin cannot answer it, and is told it does not exist")
  void otherProject() {
    UUID id = releaseDevFromAlpha();
    ServiceException refused =
        assertThrows(ServiceException.class, () -> requests.move(as(bob, beta), id, "accepted"));
    assertEquals(ServiceException.Code.NOT_FOUND, refused.code());
    assertThrows(ServiceException.class, () -> requests.reply(as(dev, alpha), id, "Me?"));
  }

  @Test
  @DisplayName("replies are a thread; each side hears the other")
  void replies() {
    UUID id = releaseDevFromAlpha();
    requests.reply(as(pam, alpha), id, "Can it wait until the 21st?");
    requests.reply(as(olga, alpha), id, "Yes.");

    RequestView view = requests.forOrganisation(as(olga, alpha)).get(0);
    assertEquals(2, view.comments().size());
    assertEquals("Pam", view.comments().get(0).author());
    assertTrue(view.canReply());
    assertEquals(2, inboxOf(pam).size()); // the request, and Olga's reply
    assertEquals(1, inboxOf(olga).size()); // Pam's reply
  }

  @Test
  @DisplayName("a project with no admin of its own: the request goes to the Org admins")
  void noProjectAdmin() {
    UUID gamma = UUID.randomUUID();
    db.projects.add(new Projects.Project(gamma, acme, "GAMMA", "Gamma", "", true, false, Instant.now()));
    UUID ola = seat("ola@acme.io", "Ola");
    grant(ola, null, "orgadmin");

    requests.raise(as(olga, alpha), gamma, "note", null, "Who runs this?", null);
    assertEquals(1, inboxOf(ola).size());
    assertTrue(inboxOf(olga).isEmpty());
  }
}
