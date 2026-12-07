package io.mtms.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.mtms.MtmsProperties;
import io.mtms.application.usecase.AccessUseCases;
import io.mtms.application.usecase.AccountUseCases;
import io.mtms.application.usecase.MutationSupport;
import io.mtms.application.usecase.NotificationUseCases;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Tenancy;
import io.mtms.infrastructure.mail.LoggingMailer;
import io.mtms.infrastructure.notify.LoggingNotifier;
import io.mtms.infrastructure.persistence.memory.InMemoryAccessRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryDatabase;
import io.mtms.infrastructure.persistence.memory.InMemoryDiscussionRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryNotificationRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryOwnerRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryProjectRepository;
import io.mtms.infrastructure.persistence.memory.InMemoryStepRepository;
import io.mtms.infrastructure.persistence.memory.InMemorySupportRepositories;
import io.mtms.infrastructure.security.JwtAccessTokenIssuer;
import io.mtms.infrastructure.security.ScryptPasswordHasher;
import io.mtms.infrastructure.security.SecurityProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * One account per email, across organisations (Phase 5, step 1).
 *
 * <p>Two organisations, Flow One and Singles, each with its own administrator. Ritu starts in
 * Flow One only. Most of what can go wrong here goes wrong quietly — a second account made where
 * one was meant, a password replaced through a link an administrator held, a name changed in one
 * organisation and not the other — so each test reads the state back rather than trusting the
 * answer.
 */
@DisplayName("one account per email, across organisations")
class AccountsAcrossOrganisationsTest {

  private static final String PASSWORD = "ritu-password-123";

  private final ScryptPasswordHasher passwords = new ScryptPasswordHasher();

  private InMemoryDatabase db;
  private InMemoryAccessRepository access;
  private AuthenticationService auth;
  private AccessUseCases accessUseCases;
  private AccountUseCases accounts;

  private final UUID flowOne = UUID.randomUUID();
  private final UUID singles = UUID.randomUUID();
  private final UUID flowProject = UUID.randomUUID();
  private final UUID singlesProject = UUID.randomUUID();

  private UUID viewerInFlow;
  private UUID viewerInSingles;
  private UUID adminFlow;
  private UUID adminSingles;
  private UUID rituInFlow;

  @BeforeEach
  void setUp() {
    db = new InMemoryDatabase();
    access = new InMemoryAccessRepository(db);
    InMemoryProjectRepository projects =
        new InMemoryProjectRepository(
            db,
            new InMemoryStepRepository(db),
            new InMemoryOwnerRepository(db),
            new InMemoryDiscussionRepository(db));
    MutationSupport support =
        new MutationSupport(
            new InMemorySupportRepositories.AuditEntries(db),
            new InMemorySupportRepositories.Outbox(db),
            projects);
    MtmsProperties properties =
        new MtmsProperties("https://tms.internal/browse", "http://localhost:6010");

    auth =
        new AuthenticationService(
            access,
            new InMemorySupportRepositories.Sessions(db),
            passwords,
            new JwtAccessTokenIssuer(
                new SecurityProperties(
                    "test-secret-test-secret-test-secret-0123", null, null, false, 300)),
            Duration.ofDays(30));
    accessUseCases =
        new AccessUseCases(
            access,
            passwords,
            new LoggingMailer(),
            support,
            new NotificationUseCases(
                new InMemoryNotificationRepository(db), access, new LoggingNotifier()),
            properties);
    accounts = new AccountUseCases(access, passwords, new LoggingMailer(), support, properties);

    tenant(flowOne, "Flow One", flowProject);
    tenant(singles, "Singles", singlesProject);
    viewerInFlow = role(flowOne, "viewer", Set.of(PermissionKey.PROJECT_VIEW));
    viewerInSingles = role(singles, "viewer", Set.of(PermissionKey.PROJECT_VIEW));

    adminFlow = seat(flowOne, "anand@azalio.io", "Anand", "anand-password-1");
    adminSingles = seat(singles, "sara@azalio.io", "Sara", "sara-password-12");
    orgWide(flowOne, adminFlow, role(flowOne, "admin", EnumSet.allOf(PermissionKey.class)));
    orgWide(singles, adminSingles, role(singles, "admin", EnumSet.allOf(PermissionKey.class)));

    rituInFlow = seat(flowOne, "ritu@azalio.io", "Ritu", PASSWORD);
    orgWide(flowOne, rituInFlow, viewerInFlow);
  }

  // --- set-up helpers --------------------------------------------------------

  private void tenant(UUID id, String name, UUID projectId) {
    access.insertTenant(
        new Tenancy.Tenant(
            id, name, name.toLowerCase().replace(' ', '-'), Tenancy.TenantStatus.ACTIVE,
            Instant.now()));
    db.projects.add(
        new Projects.Project(projectId, id, "P" + name.length(), name, "", true, false, Instant.now()));
  }

  private UUID role(UUID tenant, String key, Set<PermissionKey> keys) {
    UUID id = UUID.randomUUID();
    access.insertRole(new Tenancy.Role(id, tenant, key, key, "", "", true, keys));
    return id;
  }

  private UUID seat(UUID tenant, String email, String name, String password) {
    UUID id = UUID.randomUUID();
    access.insertUser(
        new Tenancy.UserWithSecret(
            new Tenancy.User(
                id, tenant, email, name, false, Tenancy.UserStatus.ACTIVE, null, Instant.now()),
            passwords.hash(password),
            null,
            null));
    return id;
  }

  private void orgWide(UUID tenant, UUID userId, UUID roleId) {
    access.insertMembership(
        new Tenancy.Membership(UUID.randomUUID(), tenant, userId, null, roleId, Instant.now()));
  }

  private Actor admin(UUID userId, UUID tenant, UUID project, String name, String email) {
    return new Actor(
        userId, tenant, name, email, false, project, EnumSet.allOf(PermissionKey.class),
        Set.of("admin"));
  }

  private Actor anand() {
    return admin(adminFlow, flowOne, flowProject, "Anand", "anand@azalio.io");
  }

  private Actor sara() {
    return admin(adminSingles, singles, singlesProject, "Sara", "sara@azalio.io");
  }

  private static String token(String acceptUrl) {
    return acceptUrl.substring(acceptUrl.indexOf("token=") + "token=".length());
  }

  /** Ritu, invited to Singles by its administrator and accepted with her existing password. */
  private UUID rituJoinsSingles() {
    AccessUseCases.Invited invited =
        accessUseCases.invite(sara(), " RITU@azalio.io ", "Someone Else", viewerInSingles, true);
    auth.acceptInvitation(token(invited.acceptUrl()), PASSWORD);
    return access.findByEmail("ritu@azalio.io").stream()
        .map(Tenancy.UserWithSecret::user)
        .filter(user -> user.tenantId().equals(singles))
        .findFirst()
        .orElseThrow()
        .id();
  }

  // --- tests -----------------------------------------------------------------

  @Nested
  @DisplayName("inviting an email that already has an account")
  class Joining {

    @Test
    @DisplayName("seats the same account: the name typed in the invitation is not used")
    void sameAccount() {
      AccessUseCases.Invited invited =
          accessUseCases.invite(sara(), "Ritu@Azalio.io", "Someone Else", viewerInSingles, true);

      assertEquals("Ritu", invited.displayName());
      assertEquals(2, access.findByEmail("ritu@azalio.io").size());
      assertEquals(2, access.seatsOf(rituInFlow).size());
      access.findByEmail("ritu@azalio.io")
          .forEach(seat -> assertEquals("Ritu", seat.user().displayName()));
    }

    @Test
    @DisplayName("the link asks for the existing password and never replaces it")
    void linkCannotReplacePassword() {
      AccessUseCases.Invited invited =
          accessUseCases.invite(sara(), "ritu@azalio.io", "", viewerInSingles, true);

      ServiceException refused =
          assertThrows(
              ServiceException.class,
              () -> auth.acceptInvitation(token(invited.acceptUrl()), "a-brand-new-password"));
      assertTrue(refused.getMessage().contains("already have an account"), refused.getMessage());

      AuthenticationService.Session session =
          auth.acceptInvitation(token(invited.acceptUrl()), PASSWORD);
      assertEquals(singles, session.tenantId());

      // The old password still opens the account; the one offered through the link never did.
      assertThrows(
          ServiceException.class, () -> auth.login("ritu@azalio.io", "a-brand-new-password"));
      auth.login("ritu@azalio.io", PASSWORD);
    }

    @Test
    @DisplayName("a first invitation still sets the password, and needs a real name")
    void firstInvitation() {
      assertThrows(
          ServiceException.class,
          () -> accessUseCases.invite(anand(), "new@azalio.io", "new@azalio.io", viewerInFlow, true));
      assertThrows(
          ServiceException.class,
          () -> accessUseCases.invite(anand(), "new@azalio.io", "  ", viewerInFlow, true));

      AccessUseCases.Invited invited =
          accessUseCases.invite(anand(), "New@Azalio.io", "  New   Person ", viewerInFlow, true);
      assertEquals("new@azalio.io", invited.email());
      assertEquals("New Person", invited.displayName());

      assertThrows(
          ServiceException.class, () -> auth.acceptInvitation(token(invited.acceptUrl()), "short"));
      auth.acceptInvitation(token(invited.acceptUrl()), "a-long-enough-password");
      assertEquals(flowOne, auth.login("new@azalio.io", "a-long-enough-password").tenantId());
    }

    @Test
    @DisplayName("the link says what it is for, and a new person may give their own name")
    void ownNameOnAcceptance() {
      AccessUseCases.Invited fresh =
          accessUseCases.invite(anand(), "nova@azalio.io", "Nov", viewerInFlow, true);
      AuthenticationService.InvitationPreview preview =
          auth.previewInvitation(token(fresh.acceptUrl()));
      assertEquals("new", preview.kind());
      assertEquals("Nov", preview.displayName());
      assertEquals("nova@azalio.io", preview.email());

      // A name taken by somebody else is refused, and leaves the link usable.
      assertThrows(
          ServiceException.class,
          () -> auth.acceptInvitation(token(fresh.acceptUrl()), "a-long-enough-password", "ritu"));
      assertThrows(
          ServiceException.class,
          () -> auth.acceptInvitation(token(fresh.acceptUrl()), "a-long-enough-password", "n@x.io"));
      auth.acceptInvitation(token(fresh.acceptUrl()), "a-long-enough-password", " Nova  Sharma ");
      access.findByEmail("nova@azalio.io")
          .forEach(seat -> assertEquals("Nova Sharma", seat.user().displayName()));

      // Joining with an existing account: the preview says so, and the name sent is ignored.
      AccessUseCases.Invited joining =
          accessUseCases.invite(sara(), "ritu@azalio.io", "", viewerInSingles, true);
      assertEquals("join", auth.previewInvitation(token(joining.acceptUrl())).kind());
      auth.acceptInvitation(token(joining.acceptUrl()), PASSWORD, "Ritu Renamed");
      access.findByEmail("ritu@azalio.io")
          .forEach(seat -> assertEquals("Ritu", seat.user().displayName()));

      assertThrows(ServiceException.class, () -> auth.previewInvitation("not-a-token"));
    }

    @Test
    @DisplayName("a name somebody else already has is refused, whatever its case")
    void duplicateName() {
      ServiceException refused =
          assertThrows(
              ServiceException.class,
              () -> accessUseCases.invite(sara(), "other@azalio.io", "RITU", viewerInSingles, true));
      assertEquals(ServiceException.Code.CONFLICT, refused.code());
    }
  }

  @Nested
  @DisplayName("signing in and switching")
  class Switching {

    @Test
    @DisplayName("signing in lands in the organisation last used; switching moves the session")
    void landsAndSwitches() {
      UUID rituInSingles = rituJoinsSingles();

      AuthenticationService.Session session = auth.login("ritu@azalio.io", PASSWORD);
      assertEquals(singles, session.tenantId());
      assertEquals(rituInSingles, session.userId());

      AuthenticationService.Session moved =
          auth.switchOrganisation(session.userId(), flowOne, session.refreshToken());
      assertEquals(flowOne, moved.tenantId());
      assertEquals(rituInFlow, moved.userId());

      // The session it moved from has ended.
      assertThrows(ServiceException.class, () -> auth.refresh(session.refreshToken()));

      assertEquals(flowOne, auth.login("ritu@azalio.io", PASSWORD).tenantId());
    }

    @Test
    @DisplayName("an organisation that removed them, or that they were never in, is refused")
    void refused() {
      UUID rituInSingles = rituJoinsSingles();
      Tenancy.User seat = access.findUser(singles, rituInSingles).orElseThrow();
      access.updateUser(
          new Tenancy.User(
              seat.id(), seat.tenantId(), seat.email(), seat.displayName(), false,
              Tenancy.UserStatus.DEACTIVATED, null, seat.createdAt()));

      AuthenticationService.Session session = auth.login("ritu@azalio.io", PASSWORD);
      assertEquals(flowOne, session.tenantId());

      assertThrows(
          ServiceException.class,
          () -> auth.switchOrganisation(session.userId(), singles, session.refreshToken()));
      assertThrows(
          ServiceException.class,
          () -> auth.switchOrganisation(session.userId(), UUID.randomUUID(), null));
    }

    @Test
    @DisplayName("an invitation not yet accepted is not a way in")
    void invitedIsNotOpen() {
      accessUseCases.invite(sara(), "ritu@azalio.io", "", viewerInSingles, true);
      AuthenticationService.Session session = auth.login("ritu@azalio.io", PASSWORD);

      assertEquals(flowOne, session.tenantId());
      assertThrows(
          ServiceException.class,
          () -> auth.switchOrganisation(session.userId(), singles, session.refreshToken()));
    }
  }

  @Nested
  @DisplayName("what an administrator may change about somebody also elsewhere")
  class AdministratorLimits {

    @Test
    @DisplayName("no password reset and no rename once they are in another organisation")
    void refusedOnceShared() {
      rituJoinsSingles();

      ServiceException reset =
          assertThrows(
              ServiceException.class, () -> accessUseCases.resetPassword(anand(), rituInFlow));
      assertEquals(ServiceException.Code.FORBIDDEN, reset.code());

      ServiceException rename =
          assertThrows(
              ServiceException.class,
              () -> accessUseCases.renameUser(anand(), rituInFlow, "Ritu Sharma"));
      assertEquals(ServiceException.Code.FORBIDDEN, rename.code());
    }

    @Test
    @DisplayName("both still work for somebody who is only in this organisation")
    void allowedWhenOnlyHere() {
      accessUseCases.resetPassword(anand(), rituInFlow);
      accessUseCases.renameUser(anand(), rituInFlow, "Ritu Sharma");
      assertEquals(
          "Ritu Sharma", access.findUser(flowOne, rituInFlow).orElseThrow().displayName());
    }
  }

  @Test
  @DisplayName("renaming yourself renames you in every organisation, and on what you did")
  void renameEverywhere() {
    UUID rituInSingles = rituJoinsSingles();

    db.audit.add(
        new Audit.AuditEntry(
            UUID.randomUUID(), singlesProject, null, null, Audit.Scope.PROJECT, "ACCESS",
            "something", "Ritu", Instant.now()));
    db.audit.add(
        new Audit.AuditEntry(
            UUID.randomUUID(), singlesProject, null, null, Audit.Scope.PROJECT, "ACCESS",
            "something else", "Sara", Instant.now()));
    UUID subModule = UUID.randomUUID();
    db.subModules.add(
        new Modules.SubModule(
            subModule, flowProject, "SBC", "5_SIP", null, null, null, null, Instant.now()));
    db.cells.add(new Modules.Cell(subModule, null, "filecr", "completed", "Ritu", Instant.now()));

    Actor ritu =
        new Actor(
            rituInFlow, flowOne, "Ritu", "ritu@azalio.io", false, flowProject,
            Set.of(PermissionKey.PROJECT_VIEW), Set.of("viewer"));
    accounts.renameSelf(ritu, "  Ritu   Sharma ");

    assertEquals("Ritu Sharma", access.findUser(flowOne, rituInFlow).orElseThrow().displayName());
    assertEquals(
        "Ritu Sharma", access.findUser(singles, rituInSingles).orElseThrow().displayName());
    assertTrue(db.audit.stream().anyMatch(entry -> entry.who().equals("Ritu Sharma")));
    assertTrue(db.audit.stream().anyMatch(entry -> entry.who().equals("Sara")));
    assertTrue(db.audit.stream().noneMatch(entry -> entry.who().equals("Ritu")));
    assertEquals("Ritu Sharma", db.cells.get(0).changedBy());

    // Taken names and emails as names are refused here too.
    assertThrows(ServiceException.class, () -> accounts.renameSelf(ritu, "sara"));
    assertThrows(ServiceException.class, () -> accounts.renameSelf(ritu, "ritu@azalio.io"));
  }
}
