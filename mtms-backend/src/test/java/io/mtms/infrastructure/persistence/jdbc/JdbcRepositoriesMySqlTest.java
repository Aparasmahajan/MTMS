package io.mtms.infrastructure.persistence.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.mtms.application.port.ProjectData;
import io.mtms.application.port.DiscussionData;
import io.mtms.application.port.StepData;
import io.mtms.domain.PermissionKey;
import io.mtms.domain.model.Audit;
import io.mtms.domain.model.Discussions;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Steps;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Work;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The JDBC adapters, against a real MySQL.
 *
 * <p>Until this file existed, the entire JDBC layer had never been executed — it was written,
 * type-checked and reviewed, and every test ran against the in-memory repositories instead. That
 * is a comfortable place to hide a whole class of bug that only a server can find: the first run
 * of this suite turned up a foreign key InnoDB refuses, and a driver that answers a
 * {@code java.util.UUID} parameter by writing Java serialisation bytes into the column.
 *
 * <p><b>It skips when there is no database.</b> Docker cannot pull images on this network, so the
 * server is a standalone unzip started by {@code scripts/mysql-dev.sh up}. Skipping rather than
 * failing keeps {@code mvn test} honest on a machine that has not run that script — the results
 * say "not verified here" instead of "broken".
 */
@DisplayName("the JDBC adapters, on MySQL")
class JdbcRepositoriesMySqlTest {

  private static final String URL =
      System.getProperty(
          "mtms.test.mysql.url",
          "jdbc:mysql://127.0.0.1:13306/mtms_test?sessionVariables=time_zone='%2B00:00'");
  private static final String USER = System.getProperty("mtms.test.mysql.user", "root");
  private static final String PASSWORD = System.getProperty("mtms.test.mysql.password", "");

  private static JdbcTemplate jdbc;
  private static JdbcAccessRepository access;
  private static JdbcProjectRepository projects;
  private static JdbcSubModuleRepository subModules;
  private static JdbcStepRepository steps;
  private static JdbcOwnerRepository ownerRows;
  private static JdbcDiscussionRepository discussionRows;
  private static JdbcNotificationRepository notificationRows;
  private static JdbcWorkRepository workRows;
  private static JdbcProcessRepository processRows;
  private static JdbcTicketRepository ticketRows;

  @BeforeAll
  static void migrate() {
    DataSource root = dataSource(URL.replace("/mtms_test", "/"));
    try {
      new JdbcTemplate(root)
          .execute("CREATE DATABASE IF NOT EXISTS mtms_test CHARACTER SET utf8mb4");
    } catch (Exception e) {
      Assumptions.abort(
          "No MySQL on " + URL + " — run scripts/mysql-dev.sh up to verify this layer. " + e);
    }

    DataSource ds = dataSource(URL);
    Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
    Flyway.configure().dataSource(ds).load().migrate();

    jdbc = new JdbcTemplate(ds);
    ObjectMapper mapper = new ObjectMapper();
    access = new JdbcAccessRepository(jdbc);
    steps = new JdbcStepRepository(jdbc);
    ownerRows = new JdbcOwnerRepository(jdbc);
    discussionRows = new JdbcDiscussionRepository(jdbc);
    notificationRows = new JdbcNotificationRepository(jdbc);
    workRows = new JdbcWorkRepository(jdbc);
    processRows = new JdbcProcessRepository(jdbc);
    ticketRows = new JdbcTicketRepository(jdbc);
    projects =
        new JdbcProjectRepository(
            jdbc, mapper, steps, ownerRows, discussionRows, workRows, processRows, ticketRows);
    subModules = new JdbcSubModuleRepository(jdbc, mapper);

    access.insertTenant(
        new Tenancy.Tenant(TENANT, "Flow One", "flow-one", Tenancy.TenantStatus.ACTIVE, NOW));
  }

  private static DataSource dataSource(String url) {
    DriverManagerDataSource ds = new DriverManagerDataSource(url, USER, PASSWORD);
    ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
    return ds;
  }

  // --- fixtures ---------------------------------------------------------------

  private static final UUID TENANT = UUID.randomUUID();
  private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);

  /**
   * A project of its own, per test.
   *
   * <p>Several of these assert on everything a project holds — its modules, its stages, its
   * environments. Sharing one project between them would make the results depend on the order
   * JUnit happened to run them in, which is the kind of test that passes until it matters.
   */
  private static UUID newProject() {
    UUID id = UUID.randomUUID();
    projects.insert(
        new Projects.Project(
            id, TENANT, "P" + id.toString().substring(0, 8).toUpperCase(), "Project", "",
            true, false, NOW));
    return id;
  }

  @Nested
  @DisplayName("tenancy and access")
  class Access {

    @Test
    @DisplayName("a role's permissions survive the JSON round trip")
    void rolePermissions() {
      UUID roleId = UUID.randomUUID();
      Set<PermissionKey> granted =
          Set.of(PermissionKey.PROJECT_VIEW, PermissionKey.DELIVERABLE_UPDATE);

      access.insertRole(
          new Tenancy.Role(roleId, TENANT, "dev", "Developer", "", "", true, granted));

      Tenancy.Role read = access.role(TENANT, roleId).orElseThrow();
      assertEquals(granted, read.permissions());
    }

    @Test
    @DisplayName("a user round-trips, and the timestamp comes back to the microsecond")
    void userTimestamps() {
      UUID userId = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(
                  userId, TENANT, "paras@azalio.io", "Paras", false,
                  Tenancy.UserStatus.ACTIVE, null, NOW),
              "hash", null, null));

      Tenancy.User read = access.findUser(TENANT, userId).orElseThrow();
      assertEquals("paras@azalio.io", read.email());
      // The whole point of reading a LocalDateTime and attaching UTC: no offset drift.
      assertEquals(NOW, read.createdAt());
    }

    @Test
    @DisplayName("one email in two organisations is one account: one name, one password")
    void oneAccountAcrossOrganisations() {
      UUID other = UUID.randomUUID();
      access.insertTenant(
          new Tenancy.Tenant(other, "Singles", "singles-" + other.toString().substring(0, 8),
              Tenancy.TenantStatus.ACTIVE, NOW));

      UUID here = UUID.randomUUID();
      UUID there = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(here, TENANT, "Meera@Azalio.io", "Meera", false,
                  Tenancy.UserStatus.ACTIVE, null, NOW),
              "first-hash", null, null));
      // Joins the account: the name and password offered here are ignored.
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(there, other, "meera@azalio.io", "Somebody Else", false,
                  Tenancy.UserStatus.INVITED, null, NOW),
              "", "token-hash", NOW.plusSeconds(3600)));

      assertEquals(
          1,
          jdbc.queryForObject(
              "SELECT COUNT(*) FROM accounts WHERE email = 'meera@azalio.io'", Integer.class));
      assertEquals("Meera", access.findUser(other, there).orElseThrow().displayName());
      assertEquals("first-hash", access.findUserWithSecret(there).orElseThrow().passwordHash());
      assertEquals(2, access.seatsOf(here).size());

      // Lands where they were last.
      access.recordLogin(there, NOW);
      assertEquals(other, access.findByEmail(" MEERA@azalio.io").get(0).user().tenantId());
      access.recordLogin(here, NOW);
      assertEquals(TENANT, access.findByEmail("meera@azalio.io").get(0).user().tenantId());

      // A rename and a password are the account's, so every seat's; status stays per seat.
      Tenancy.User seat = access.findUser(TENANT, here).orElseThrow();
      access.updateUser(
          new Tenancy.User(seat.id(), seat.tenantId(), seat.email(), "Meera Iyer", false,
              Tenancy.UserStatus.DEACTIVATED, null, seat.createdAt()));
      access.updatePassword(here, "second-hash");

      Tenancy.UserWithSecret elsewhere = access.findUserWithSecret(there).orElseThrow();
      assertEquals("Meera Iyer", elsewhere.user().displayName());
      assertEquals("second-hash", elsewhere.passwordHash());
      assertEquals(Tenancy.UserStatus.INVITED, elsewhere.user().status());
      assertEquals(
          "Meera Iyer",
          jdbc.queryForObject(
              "SELECT display_name FROM users WHERE id = ?", String.class, there.toString()));
      assertEquals(
          java.util.Optional.of("meera@azalio.io"), access.emailOfAccountNamed("MEERA IYER"));
    }

    @Test
    @DisplayName("renaming rewrites the name on records in that person's organisations only")
    void rewriteRecordedName() {
      UUID project = newProject();
      UUID person = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(person, TENANT, "kabir@azalio.io", "Kabir", false,
                  Tenancy.UserStatus.ACTIVE, null, NOW),
              "hash", null, null));

      UUID strangers = UUID.randomUUID();
      access.insertTenant(
          new Tenancy.Tenant(strangers, "Elsewhere", "elsewhere-" + strangers.toString().substring(0, 8),
              Tenancy.TenantStatus.ACTIVE, NOW));
      UUID theirProject = UUID.randomUUID();
      projects.insert(
          new Projects.Project(theirProject, strangers, "ELSE" + theirProject.toString().substring(0, 4),
              "Else", "", true, false, NOW));

      for (UUID p : new UUID[] {project, theirProject}) {
        jdbc.update(
            "INSERT INTO audit_entries (id, project_id, scope, label, what, who, at)"
                + " VALUES (?, ?, 'project', 'ACCESS', 'x', 'Kabir', ?)",
            UUID.randomUUID().toString(), p.toString(), java.sql.Timestamp.from(NOW));
      }

      access.rewriteRecordedName(person, "Kabir", "Kabir Singh");

      assertEquals(
          "Kabir Singh",
          jdbc.queryForObject(
              "SELECT who FROM audit_entries WHERE project_id = ?", String.class, project.toString()));
      // Another organisation's Kabir, who is not this person, is left alone.
      assertEquals(
          "Kabir",
          jdbc.queryForObject(
              "SELECT who FROM audit_entries WHERE project_id = ?", String.class,
              theirProject.toString()));
    }
  }

  @Nested
  @DisplayName("projects and configuration")
  class Configuration {

    @Test
    @DisplayName("bumpRevision is atomic and returns what it set")
    void revision() {
      UUID PROJECT = newProject();
      long first = projects.bumpRevision(PROJECT);
      long second = projects.bumpRevision(PROJECT);
      assertEquals(first + 1, second);
      assertEquals(second, projects.currentRevision(PROJECT));
    }

    @Test
    @DisplayName("a column's allowed set survives the JSON round trip")
    void columnAllowed() {
      UUID PROJECT = newProject();
      Projects.DeliverableColumn column =
          new Projects.DeliverableColumn(
              UUID.randomUUID(), PROJECT, "filecr_prod", "PROD", "NEI code — prod",
              List.of("notloaded", "loaded"), true, 3, "prod", "filecr", "FILECR");
      projects.insertColumn(column);

      Projects.DeliverableColumn read = projects.column(PROJECT, "filecr_prod").orElseThrow();
      assertEquals(List.of("notloaded", "loaded"), read.allowed());
      assertEquals("prod", read.environment());
      assertEquals("FILECR", read.groupLabel());
    }

    @Test
    @DisplayName("subModules are rows in the subModules table, and read back as a config list")
    void moduleNames() {
      UUID PROJECT = newProject();
      projects.addConfigValue(PROJECT, Projects.ConfigList.MODULES, "SBC", 0);
      projects.addConfigValue(PROJECT, Projects.ConfigList.MODULES, "MRF", 0);
      // Adding the same one twice must not duplicate it.
      projects.addConfigValue(PROJECT, Projects.ConfigList.MODULES, "SBC", 0);

      assertEquals(List.of("SBC", "MRF"), projects.config(PROJECT).moduleNames());

      projects.removeConfigValue(PROJECT, Projects.ConfigList.MODULES, "MRF");
      assertEquals(List.of("SBC"), projects.config(PROJECT).moduleNames());
    }

    @Test
    @DisplayName("an ordinary config list still appends in order and ignores duplicates")
    void configLists() {
      UUID PROJECT = newProject();
      projects.addConfigValue(PROJECT, Projects.ConfigList.STAGES, "Not started", 0);
      projects.addConfigValue(PROJECT, Projects.ConfigList.STAGES, "In UT", 0);
      projects.addConfigValue(PROJECT, Projects.ConfigList.STAGES, "Not started", 0);

      List<String> labels = projects.config(PROJECT).stages().stream().map(Projects.Stage::label).toList();
      assertEquals(List.of("Not started", "In UT"), labels);
    }

    @Test
    @DisplayName("an environment upserts rather than duplicating, and the flag flips")
    void environments() {
      UUID PROJECT = newProject();
      projects.insertEnvironment(PROJECT, new Projects.Environment("lab", "Lab", "LAB", true), 0);
      projects.insertEnvironment(PROJECT, new Projects.Environment("lab", "Lab", "LAB", true), 0);
      assertEquals(1, projects.config(PROJECT).environments().size());

      projects.setEnvironmentEnabled(PROJECT, "lab", false);
      assertFalse(projects.config(PROJECT).environments().get(0).enabled());
    }
  }

  @Nested
  @DisplayName("sub-subModules, sub-activities and cells")
  class SubModuleStorage {

    @Test
    @DisplayName("inserting a sub-module creates its module, and reading joins it back")
    void insertCreatesModule() {
      UUID PROJECT = newProject();
      UUID subModuleId = UUID.randomUUID();
      subModules.insert(
          new Modules.SubModule(
              subModuleId, PROJECT, "SBC", "5_ADDITION_DELETION", null, LocalDate.of(2026, 9, 30), null, null, NOW));

      Modules.SubModule read = subModules.find(PROJECT, subModuleId).orElseThrow();
      assertEquals("SBC", read.moduleName());
      assertEquals("5_ADDITION_DELETION", read.name());
      assertEquals(LocalDate.of(2026, 9, 30), read.fniTargetDate());
      assertTrue(subModules.existsByIdentity(PROJECT, "SBC", "5_ADDITION_DELETION"));
    }

    @Test
    @DisplayName("a second sub-module on the same module reuses it rather than duplicating it")
    void moduleIsReused() {
      UUID PROJECT = newProject();
      UUID first = UUID.randomUUID();
      UUID second = UUID.randomUUID();
      subModules.insert(new Modules.SubModule(first, PROJECT, "CFX", "128_TGRP", null, null, null, null, NOW));
      subModules.insert(new Modules.SubModule(second, PROJECT, "CFX", "131_CODEC", null, null, null, null, NOW));

      Integer moduleRows =
          jdbc.queryForObject(
              "SELECT count(*) FROM modules WHERE project_id = ? AND name = 'CFX'",
              Integer.class,
              PROJECT.toString());
      assertEquals(1, moduleRows);
    }

    @Test
    @DisplayName("a cell upserts on its own row and on a sub-activity's, without colliding")
    void cellUpsert() {
      UUID PROJECT = newProject();
      UUID subModuleId = UUID.randomUUID();
      subModules.insert(new Modules.SubModule(subModuleId, PROJECT, "DSR", "10006_HOST", null, null, null, null, NOW));

      UUID subId = UUID.randomUUID();
      subModules.insertSubActivity(new Modules.SubActivity(subId, subModuleId, "Addition", 0));

      // The sub-module's own row, then the same column on a sub-activity: different rows.
      subModules.upsertCell(new Modules.Cell(subModuleId, null, "filecr_prod", "loaded", "Paras", NOW));
      subModules.upsertCell(new Modules.Cell(subModuleId, subId, "filecr_prod", "notloaded", "Paras", NOW));
      assertEquals(2, subModules.cells(subModuleId).size());

      // Upserting the own row again updates rather than inserting.
      subModules.upsertCell(new Modules.Cell(subModuleId, null, "filecr_prod", "notloaded", "Bhavnish", NOW));
      assertEquals(2, subModules.cells(subModuleId).size());

      Optional<Modules.Cell> own = subModules.cell(subModuleId, null, "filecr_prod");
      assertEquals("notloaded", own.orElseThrow().status());
      assertEquals("Bhavnish", own.orElseThrow().changedBy());

      // And the null-safe lookup finds the sub-activity's row separately.
      assertEquals("notloaded", subModules.cell(subModuleId, subId, "filecr_prod").orElseThrow().status());
    }

    @Test
    @DisplayName("off-vocabulary counting reads the allowed set as JSON")
    void offVocabulary() {
      UUID PROJECT = newProject();
      UUID subModuleId = UUID.randomUUID();
      subModules.insert(new Modules.SubModule(subModuleId, PROJECT, "EIR", "1030_IMEI", null, null, null, null, NOW));
      subModules.upsertCell(new Modules.Cell(subModuleId, null, "oh", "created", "Paras", NOW));
      subModules.upsertCell(new Modules.Cell(subModuleId, null, "oh", "created", "Paras", NOW));

      assertEquals(0, projects.offVocabularyCount(PROJECT, "oh", List.of("created", "notcreated")));
      assertEquals(1, projects.offVocabularyCount(PROJECT, "oh", List.of("notcreated")));
      // An empty allowed list makes every filled-in cell off-vocabulary, which is right.
      assertEquals(1, projects.offVocabularyCount(PROJECT, "oh", List.of()));
    }
  }

  @Nested
  @DisplayName("loading a whole project")
  class SnapshotLoad {

    /**
     * The read behind every page of the application, and the one the first pass at this suite
     * missed entirely.
     *
     * <p>Testing each repository method separately left {@code load()} uncovered, and it had
     * never been ported: it still asked for {@code subactivities}, and for {@code modules} as
     * though that table held what is now in {@code sub_modules}. Every one of those queries
     * throws against the real schema. Covering the composite read rather than only its parts is
     * the point of this test — a projection assembled from seven queries is exactly where a
     * missed rename hides.
     */
    @Test
    @DisplayName("every list comes back joined to the right project")
    void loadsEveryList() {
      UUID PROJECT = newProject();
      UUID subModuleId = UUID.randomUUID();
      subModules.insert(
          new Modules.SubModule(
              subModuleId, PROJECT, "SBC", "147_SIP_FILTER", null, null, null, null, NOW));

      UUID subActivityId = UUID.randomUUID();
      subModules.insertSubActivity(new Modules.SubActivity(subActivityId, subModuleId, "Addition", 0));
      subModules.upsertCell(
          new Modules.Cell(subModuleId, subActivityId, "filecr_prod", "loaded", "Narayana", NOW));
      subModules.insertLink(
          new Modules.Link(UUID.randomUUID(), subModuleId, "ticket", "SBC-1", "https://x/SBC-1"));

      ProjectData data = projects.load(TENANT, PROJECT).orElseThrow();

      assertEquals(1, data.subModules().size());
      assertEquals("SBC", data.subModules().get(0).moduleName());
      assertEquals(List.of("Addition"), data.subActivities().stream().map(Modules.SubActivity::name).toList());
      assertEquals(1, data.cells().size());
      assertEquals(subActivityId, data.cells().get(0).subActivityId());
      assertEquals("loaded", data.cells().get(0).status());
      assertEquals(1, data.links().size());
      assertEquals("SBC-1", data.links().get(0).label());
    }

    /**
     * Another project's rows must not appear. The joins reach sub-modules through a foreign key
     * rather than filtering on {@code project_id} directly, so a join written against the wrong
     * table would still return rows — just the wrong ones.
     */
    @Test
    @DisplayName("one project's load does not see another's rows")
    void isolatesProjects() {
      UUID mine = newProject();
      UUID theirs = newProject();
      subModules.insert(
          new Modules.SubModule(UUID.randomUUID(), theirs, "CFX", "OTHER", null, null, null, null, NOW));

      assertTrue(projects.load(TENANT, mine).orElseThrow().subModules().isEmpty());
      assertEquals(1, projects.load(TENANT, theirs).orElseThrow().subModules().size());
    }

    /** `key` is reserved in MySQL, and this lookup was the one place still missing its backticks. */
    @Test
    @DisplayName("a project is findable by its key")
    void findsByKey() {
      UUID PROJECT = newProject();
      String key = projects.findById(TENANT, PROJECT).orElseThrow().key();
      assertEquals(PROJECT, projects.findByKey(TENANT, key).orElseThrow().id());
    }

    /** The count beside each project in the switcher — sub-modules, not modules. */
    @Test
    @DisplayName("the switcher counts sub-subModules, and shows empty projects as zero")
    void countsSubModules() {
      UUID PROJECT = newProject();
      assertEquals(0, projects.subModuleCounts(TENANT).get(PROJECT));

      subModules.insert(
          new Modules.SubModule(UUID.randomUUID(), PROJECT, "SBC", "A", null, null, null, null, NOW));
      subModules.insert(
          new Modules.SubModule(UUID.randomUUID(), PROJECT, "SBC", "B", null, null, null, null, NOW));
      // Two sub-modules on one module. Counting modules would say 1.
      assertEquals(2, projects.subModuleCounts(TENANT).get(PROJECT));
    }
  }

  @Nested
  @DisplayName("audit")
  class AuditTrail {

    @Test
    @DisplayName("an entry appends and reads back most-recent-first")
    void append() {
      UUID PROJECT = newProject();
      var entries = new JdbcSupportRepositories.AuditEntries(jdbc);
      UUID subModuleId = UUID.randomUUID();
      subModules.insert(new Modules.SubModule(subModuleId, PROJECT, "MRF", "Announcement", null, null, null, null, NOW));

      entries.append(
          new Audit.AuditEntry(
              UUID.randomUUID(), PROJECT, subModuleId, null, Audit.Scope.CELL,
              "FILECR·PROD", "Not Loaded → Loaded", "Narayana", NOW));

      List<Audit.AuditEntry> read = entries.recent(PROJECT, 10);
      assertEquals(1, read.size());
      assertEquals("FILECR·PROD", read.get(0).label());
      assertEquals(subModuleId, read.get(0).subModuleId());
      assertEquals(NOW, read.get(0).at());
    }
  }

  /**
   * Steps, against the real server.
   *
   * <p>Five of these exist because of things only InnoDB says out loud: a CHECK constraint that
   * refuses a blocked row with no reason, a cascade that takes a step's history with its entry,
   * and a join table that empties itself when a role is deleted. None of that is true of the
   * in-memory repository, so none of it would ever have been noticed there.
   */
  @Nested
  @DisplayName("steps")
  class StepStorage {

    private UUID role(String key) {
      UUID id = UUID.randomUUID();
      access.insertRole(
          new Tenancy.Role(id, TENANT, key, key.toUpperCase(), "", "", false, Set.of(PermissionKey.PROJECT_VIEW)));
      return id;
    }

    private UUID subModule(UUID projectId, String name) {
      UUID id = UUID.randomUUID();
      subModules.insert(
          new Modules.SubModule(id, projectId, "SBC", name, null, null, null, null, NOW));
      return id;
    }

    @Test
    @DisplayName("a definition round-trips with the roles allowed to tick it")
    void definitionRoles() {
      UUID project = newProject();
      UUID qa = role("qa" + UUID.randomUUID().toString().substring(0, 6));
      UUID sme = role("sme" + UUID.randomUUID().toString().substring(0, 6));

      UUID id = UUID.randomUUID();
      steps.insertDefinition(
          new Steps.Definition(id, project, "Received CIQ", "from the customer", Set.of(qa, sme), null, NOW));

      Steps.Definition read = steps.definition(project, id).orElseThrow();
      assertEquals(Set.of(qa, sme), read.roleIds());
      assertEquals("from the customer", read.description());
      assertEquals(NOW, read.createdAt());
    }

    @Test
    @DisplayName("the order lives on the entry, so one step is first here and third there")
    void orderIsPerList() {
      UUID project = newProject();
      UUID one = subModule(project, "ACTIVITY_ONE");
      UUID two = subModule(project, "ACTIVITY_TWO");

      UUID ciq = UUID.randomUUID();
      UUID test = UUID.randomUUID();
      steps.insertDefinition(new Steps.Definition(ciq, project, "CIQ", "", Set.of(), null, NOW));
      steps.insertDefinition(new Steps.Definition(test, project, "Testing", "", Set.of(), null, NOW));

      UUID listA = UUID.randomUUID();
      UUID listB = UUID.randomUUID();
      steps.insertList(
          new Steps.StepList(listA, project, "config1", Scope.SUB_MODULE, one, true, null, NOW));
      steps.insertList(
          new Steps.StepList(listB, project, "config2", Scope.SUB_MODULE, two, false, null, NOW));

      steps.insertEntry(new Steps.Entry(UUID.randomUUID(), listA, ciq, 0));
      steps.insertEntry(new Steps.Entry(UUID.randomUUID(), listA, test, 1));
      // The same two steps, the other way round.
      steps.insertEntry(new Steps.Entry(UUID.randomUUID(), listB, test, 0));
      steps.insertEntry(new Steps.Entry(UUID.randomUUID(), listB, ciq, 1));

      StepData data = steps.load(project);
      assertEquals("CIQ", data.resolve(Scope.SUB_MODULE, one).get(0).entries().get(0).definition().name());
      assertEquals("Testing", data.resolve(Scope.SUB_MODULE, two).get(0).entries().get(0).definition().name());
    }

    @Test
    @DisplayName("a tick round-trips, and the event that made it stays")
    void tickAndEvent() {
      UUID project = newProject();
      UUID subModuleId = subModule(project, "ACTIVITY_TICK");
      UUID userId = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(userId, TENANT, userId + "@azalio.io", "Vinayak", false,
                  Tenancy.UserStatus.ACTIVE, null, NOW),
              "hash", null, null));

      UUID definition = UUID.randomUUID();
      steps.insertDefinition(new Steps.Definition(definition, project, "Testing done", "", Set.of(), null, NOW));

      UUID listId = UUID.randomUUID();
      steps.insertList(
          new Steps.StepList(listId, project, "config1", Scope.SUB_MODULE, subModuleId, false, null, NOW));
      UUID entryId = UUID.randomUUID();
      steps.insertEntry(new Steps.Entry(entryId, listId, definition, 0));

      steps.upsertProgress(new Steps.Progress(entryId, Steps.State.DONE, null, userId, NOW));
      steps.appendEvent(
          new Steps.Event(UUID.randomUUID(), entryId, Steps.State.TODO, Steps.State.DONE, false, null, userId, "Vinayak", NOW));

      StepData data = steps.load(project);
      assertEquals(Steps.State.DONE, data.resolveOne(steps.list(project, listId).orElseThrow())
          .entries().get(0).progress().state());
      assertEquals(NOW, data.eventsOf(entryId).get(0).at());
      // The display name comes from the LEFT JOIN, not from the event row.
      assertEquals("Vinayak", data.eventsOf(entryId).get(0).byName());
    }

    /** The CHECK constraint. MySQL below 8.0.16 parses this and ignores it — hence the minimum. */
    @Test
    @DisplayName("MySQL refuses a blocked step with no reason")
    void blockedNeedsAReason() {
      UUID project = newProject();
      UUID subModuleId = subModule(project, "ACTIVITY_BLOCK");
      UUID definition = UUID.randomUUID();
      steps.insertDefinition(new Steps.Definition(definition, project, "Prod load", "", Set.of(), null, NOW));

      UUID listId = UUID.randomUUID();
      steps.insertList(
          new Steps.StepList(listId, project, "config1", Scope.SUB_MODULE, subModuleId, false, null, NOW));
      UUID entryId = UUID.randomUUID();
      steps.insertEntry(new Steps.Entry(entryId, listId, definition, 0));

      assertThrows(
          Exception.class,
          () -> steps.upsertProgress(new Steps.Progress(entryId, Steps.State.BLOCKED, null, null, NOW)));
    }

    @Test
    @DisplayName("archiving a step hides it from the checklists and keeps its history")
    void archivingKeepsHistory() {
      UUID project = newProject();
      UUID subModuleId = subModule(project, "ACTIVITY_ARCHIVE");
      UUID definition = UUID.randomUUID();
      steps.insertDefinition(new Steps.Definition(definition, project, "Old step", "", Set.of(), null, NOW));

      UUID listId = UUID.randomUUID();
      steps.insertList(
          new Steps.StepList(listId, project, "config1", Scope.SUB_MODULE, subModuleId, false, null, NOW));
      UUID entryId = UUID.randomUUID();
      steps.insertEntry(new Steps.Entry(entryId, listId, definition, 0));
      steps.appendEvent(
          new Steps.Event(UUID.randomUUID(), entryId, Steps.State.TODO, Steps.State.DONE, false, null, null, null, NOW));

      steps.archiveDefinition(definition, NOW);

      StepData data = steps.load(project);
      assertTrue(data.resolve(Scope.SUB_MODULE, subModuleId).get(0).entries().isEmpty());
      // Gone from the screen, still in the record. That is the whole point of archiving.
      assertEquals(1, data.eventsOf(entryId).size());
    }

    @Test
    @DisplayName("one project cannot see another's checklists")
    void isolatesProjects() {
      UUID mine = newProject();
      UUID theirs = newProject();
      UUID subModuleId = subModule(theirs, "ACTIVITY_THEIRS");

      UUID definition = UUID.randomUUID();
      steps.insertDefinition(new Steps.Definition(definition, theirs, "Theirs", "", Set.of(), null, NOW));
      UUID listId = UUID.randomUUID();
      steps.insertList(
          new Steps.StepList(listId, theirs, "config1", Scope.SUB_MODULE, subModuleId, false, null, NOW));
      steps.insertEntry(new Steps.Entry(UUID.randomUUID(), listId, definition, 0));

      assertTrue(steps.load(mine).lists().isEmpty());
      assertTrue(steps.load(mine).definitions().isEmpty());
      assertEquals(1, steps.load(theirs).lists().size());
    }
  }

  @Nested
  @DisplayName("per-project wording")
  class Vocabulary {

    @Test
    @DisplayName("the three labels round-trip, and a new project starts on the defaults")
    void roundTrip() {
      UUID project = newProject();
      assertEquals("Module", projects.findById(TENANT, project).orElseThrow().vocabulary().module());

      projects.updateVocabulary(project, new Projects.Vocabulary("Node", "Activity", "Sub-activity"));

      Projects.Vocabulary read = projects.findById(TENANT, project).orElseThrow().vocabulary();
      assertEquals("Node", read.module());
      assertEquals("Activity", read.subModule());
      assertEquals("Sub-activity", read.subActivity());
    }

    /** Renaming or archiving a project must not quietly reset the words it chose. */
    @Test
    @DisplayName("an ordinary project update leaves the wording alone")
    void updateDoesNotResetWording() {
      UUID project = newProject();
      projects.updateVocabulary(project, new Projects.Vocabulary("Node", "Activity", "Piece"));

      Projects.Project current = projects.findById(TENANT, project).orElseThrow();
      projects.update(
          new Projects.Project(
              current.id(), current.tenantId(), current.key(), "Renamed", current.description(),
              current.configured(), current.archived(), current.createdAt()));

      assertEquals("Node", projects.findById(TENANT, project).orElseThrow().vocabulary().module());
    }
  }

  @Nested
  @DisplayName("moving a sub-module between modules")
  class MoveModule {

    @Test
    @DisplayName("it changes the module and keeps every cell")
    void keepsCells() {
      UUID project = newProject();
      UUID id = UUID.randomUUID();
      subModules.insert(
          new Modules.SubModule(id, project, "SBC", "ACTIVITY_MOVE", null, null, null, null, NOW));
      subModules.upsertCell(new Modules.Cell(id, null, "filecr_prod", "prod", "Narayana", NOW));

      Modules.SubModule current = subModules.find(project, id).orElseThrow();
      subModules.update(
          new Modules.SubModule(
              current.id(), current.projectId(), "CFX", current.name(), current.libraryEntryId(),
              current.fniTargetDate(), current.fniClosedAt(), current.fniClosedBy(),
              current.createdAt()));

      assertEquals("CFX", subModules.find(project, id).orElseThrow().moduleName());
      // The deliverable row travels with it: what was loaded is a fact about the work, not
      // about which heading it was filed under.
      assertEquals("prod", subModules.cells(id).get(0).status());
    }
  }

  /**
   * Owners, against the real server.
   *
   * <p>These exist for one reason: the uniqueness rule is enforced by an index over a GENERATED
   * column that folds a null {@code role_id} to the sentinel {@code '~any'}. In SQL
   * {@code NULL <> NULL}, so a plain UNIQUE would happily record the same person as the overall
   * owner of one thing five times — and the in-memory repository, which has no indexes at all,
   * cannot tell you whether the real one works.
   */
  @Nested
  @DisplayName("owners")
  class OwnerStorage {

    private UUID person(String name) {
      UUID id = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(
                  id, TENANT, id + "@azalio.io", name, false,
                  Tenancy.UserStatus.ACTIVE, null, NOW),
              "hash", null, null));
      return id;
    }

    private UUID roleNamed(String key) {
      UUID id = UUID.randomUUID();
      access.insertRole(
          new Tenancy.Role(
              id, TENANT, key + UUID.randomUUID().toString().substring(0, 6), key, "", "", false,
              Set.of(PermissionKey.PROJECT_VIEW)));
      return id;
    }

    @Test
    @DisplayName("an overall owner and a team owner sit side by side on one thing")
    void overallAndTeam() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();
      UUID qa = roleNamed("QA");

      ownerRows.insert(
          new Owners.Owner(UUID.randomUUID(), project, Scope.SUB_MODULE, scope, null, person("Paras"), NOW));
      ownerRows.insert(
          new Owners.Owner(UUID.randomUUID(), project, Scope.SUB_MODULE, scope, qa, person("Vinayak"), NOW));

      List<Owners.Owner> rows = ownerRows.findByScope(project, Scope.SUB_MODULE, scope);
      assertEquals(2, rows.size());
      assertEquals(1, rows.stream().filter(Owners.Owner::isOverall).count());
    }

    /** The sentinel. Without it this would insert twice and the screen would print them twice. */
    @Test
    @DisplayName("the same overall owner twice is one row, because NULL folds to a sentinel")
    void nullRoleIsStillUnique() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();
      UUID paras = person("Paras");

      ownerRows.insert(
          new Owners.Owner(UUID.randomUUID(), project, Scope.SUB_MODULE, scope, null, paras, NOW));
      ownerRows.insert(
          new Owners.Owner(UUID.randomUUID(), project, Scope.SUB_MODULE, scope, null, paras, NOW));

      assertEquals(1, ownerRows.findByScope(project, Scope.SUB_MODULE, scope).size());
    }

    @Test
    @DisplayName("one person can own the same thing for two different teams")
    void samePersonTwoTeams() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();
      UUID paras = person("Paras");

      ownerRows.insert(
          new Owners.Owner(UUID.randomUUID(), project, Scope.SUB_MODULE, scope, roleNamed("QA"), paras, NOW));
      ownerRows.insert(
          new Owners.Owner(UUID.randomUUID(), project, Scope.SUB_MODULE, scope, roleNamed("Dev"), paras, NOW));

      assertEquals(2, ownerRows.findByScope(project, Scope.SUB_MODULE, scope).size());
    }

    @Test
    @DisplayName("levels do not inherit — the same id at two scopes is two different things")
    void scopesAreIndependent() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();

      ownerRows.insert(
          new Owners.Owner(UUID.randomUUID(), project, Scope.MODULE, scope, null, person("Paras"), NOW));

      assertEquals(1, ownerRows.findByScope(project, Scope.MODULE, scope).size());
      assertTrue(ownerRows.findByScope(project, Scope.SUB_MODULE, scope).isEmpty());
    }

    @Test
    @DisplayName("one project cannot see another's owners")
    void isolatesProjects() {
      UUID mine = newProject();
      UUID theirs = newProject();
      UUID scope = UUID.randomUUID();

      ownerRows.insert(
          new Owners.Owner(UUID.randomUUID(), theirs, Scope.SUB_MODULE, scope, null, person("Paras"), NOW));

      assertTrue(ownerRows.load(mine).isEmpty());
      assertEquals(1, ownerRows.load(theirs).size());
    }

    @Test
    @DisplayName("dates, status, stamps and cascade survive a round trip")
    void assignmentFields() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();
      java.time.LocalDate start = java.time.LocalDate.of(2027, 1, 4);
      java.time.LocalDate due = java.time.LocalDate.of(2027, 1, 15);
      Owners.Owner row =
          new Owners.Owner(UUID.randomUUID(), project, Scope.MODULE, scope, roleNamed("Dev"),
              person("Bhavnish"), NOW, start, due, Owners.Status.NOT_STARTED, null, null, true);
      ownerRows.insert(row);

      Owners.Owner read = ownerRows.find(project, row.id()).orElseThrow();
      assertEquals(start, read.plannedStart());
      assertEquals(due, read.dueDate());
      assertEquals(Owners.Status.NOT_STARTED, read.status());
      assertTrue(read.cascadeDown());

      ownerRows.update(read.withStatus(Owners.Status.DONE, NOW).withDates(null, due));
      Owners.Owner done = ownerRows.find(project, row.id()).orElseThrow();
      assertEquals(Owners.Status.DONE, done.status());
      assertNull(done.plannedStart());
      assertEquals(NOW, done.startedAt());
      assertEquals(NOW, done.finishedAt());
    }

    @Test
    @DisplayName("the schema refuses a due date before the planned start")
    void dateOrderConstraint() {
      UUID project = newProject();
      Owners.Owner row =
          new Owners.Owner(UUID.randomUUID(), project, Scope.MODULE, UUID.randomUUID(), null,
              person("Bhavnish"), NOW, java.time.LocalDate.of(2027, 2, 1),
              java.time.LocalDate.of(2027, 1, 1), Owners.Status.NOT_STARTED, null, null, false);
      assertThrows(Exception.class, () -> ownerRows.insert(row));
    }
  }

  /**
   * Discussions, against the real server.
   *
   * <p>The one worth having is {@code authorSurvivesTheAccount}: {@code ON DELETE SET NULL} on
   * the author is what keeps a comment when somebody leaves, and it is a promise only the
   * database makes. The in-memory repository has no foreign keys, so it would pass either way.
   */
  @Nested
  @DisplayName("discussions")
  class DiscussionStorage {

    private UUID author(String name) {
      UUID id = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(
                  id, TENANT, id + "@azalio.io", name, false,
                  Tenancy.UserStatus.ACTIVE, null, NOW),
              "hash", null, null));
      return id;
    }

    private UUID threadOn(UUID project, UUID scope, UUID by, String topic) {
      UUID id = UUID.randomUUID();
      discussionRows.insertThread(
          new Discussions.Thread(id, project, Scope.SUB_MODULE, scope, topic, by, "", NOW, null));
      return id;
    }

    @Test
    @DisplayName("a thread and its comments round-trip, with the author's name joined on")
    void roundTrip() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();
      UUID paras = author("Paras");
      UUID thread = threadOn(project, scope, paras, "Vendor has not answered");

      discussionRows.insertComment(
          new Discussions.Comment(
              UUID.randomUUID(), thread, paras, "", "Chased them again today.", NOW, null, null));

      DiscussionData data = discussionRows.load(project);
      assertEquals(1, data.threadsOn(Scope.SUB_MODULE, scope).size());
      assertEquals("Paras", data.threadsOn(Scope.SUB_MODULE, scope).get(0).createdByName());
      assertEquals("Paras", data.commentsOn(thread).get(0).authorName());
      assertEquals(NOW, data.commentsOn(thread).get(0).createdAt());
    }

    /** ON DELETE SET NULL. What was said outlives who said it — a promise only InnoDB keeps. */
    @Test
    @DisplayName("a comment survives its author's account being removed")
    void authorSurvivesTheAccount() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();
      UUID leaver = author("Leaver");
      UUID thread = threadOn(project, scope, leaver, "Why we skipped lab");

      discussionRows.insertComment(
          new Discussions.Comment(
              UUID.randomUUID(), thread, leaver, "", "Lab was down for the window.", NOW, null, null));

      jdbc.update("DELETE FROM users WHERE id = ?", leaver.toString());

      DiscussionData data = discussionRows.load(project);
      assertEquals(1, data.commentsOn(thread).size(), "the comment must not go with the account");
      // The LEFT JOIN finds nobody, and the mapper says so rather than printing a bare uuid.
      assertEquals("a removed account", data.commentsOn(thread).get(0).authorName());
    }

    @Test
    @DisplayName("naming somebody twice in one comment is one mention, not two")
    void mentionsAreUnique() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();
      UUID paras = author("Paras");
      UUID vinayak = author("Vinayak");
      UUID thread = threadOn(project, scope, paras, "Testing");

      UUID commentId = UUID.randomUUID();
      discussionRows.insertComment(
          new Discussions.Comment(commentId, thread, paras, "", "@Vinayak @Vinayak", NOW, null, null));

      discussionRows.insertMentions(commentId, Discussions.Mention.THREAD, List.of(vinayak));
      discussionRows.insertMentions(commentId, Discussions.Mention.THREAD, List.of(vinayak));

      assertEquals(1, discussionRows.load(project).mentionedIn(commentId).size());
    }

    @Test
    @DisplayName("archiving a thread hides it and keeps every comment on it")
    void archivingKeepsComments() {
      UUID project = newProject();
      UUID scope = UUID.randomUUID();
      UUID paras = author("Paras");
      UUID thread = threadOn(project, scope, paras, "Settled");

      discussionRows.insertComment(
          new Discussions.Comment(
              UUID.randomUUID(), thread, paras, "", "Agreed, prod only.", NOW, null, null));
      discussionRows.archiveThread(thread, NOW);

      DiscussionData data = discussionRows.load(project);
      assertTrue(data.threadsOn(Scope.SUB_MODULE, scope).isEmpty(), "hidden from the screen");
      assertEquals(1, data.commentsOn(thread).size(), "and still readable underneath");
    }

    @Test
    @DisplayName("one project cannot see another's discussion")
    void isolatesProjects() {
      UUID mine = newProject();
      UUID theirs = newProject();
      UUID paras = author("Paras");
      threadOn(theirs, UUID.randomUUID(), paras, "Theirs");

      assertTrue(discussionRows.load(mine).threads().isEmpty());
      assertEquals(1, discussionRows.load(theirs).threads().size());
    }
  }

  @Nested
  @DisplayName("hideable roles")
  class RoleVisibility {

    /** V2 added this column. Reading it back is what proves the migration ran. */
    @Test
    @DisplayName("a role hides and comes back, and nothing else about it moves")
    void hideAndShow() {
      UUID roleId = UUID.randomUUID();
      access.insertRole(
          new Tenancy.Role(
              roleId, TENANT, "fe" + UUID.randomUUID().toString().substring(0, 6),
              "Field Engineer", "hardware", "", false, Set.of(PermissionKey.PROJECT_VIEW)));

      assertFalse(access.role(TENANT, roleId).orElseThrow().isHidden());

      access.setRoleArchived(roleId, NOW);
      Tenancy.Role hidden = access.role(TENANT, roleId).orElseThrow();
      assertTrue(hidden.isHidden());
      assertEquals(NOW, hidden.archivedAt());
      assertEquals("Field Engineer", hidden.name(), "hiding is not an edit");
      assertEquals(Set.of(PermissionKey.PROJECT_VIEW), hidden.permissions());

      access.setRoleArchived(roleId, null);
      assertFalse(access.role(TENANT, roleId).orElseThrow().isHidden());
    }
  }

  /**
   * Inboxes, against the real server.
   *
   * <p>The one that could not be checked any other way is {@code goesWithTheAccount}: the
   * foreign key on notifications is {@code ON DELETE CASCADE}, and it is the opposite choice
   * from comments and step events on purpose — those are a record of what happened and outlive
   * the person, a notification is a message addressed to one, and a message to nobody is not
   * worth keeping.
   */
  @Nested
  @DisplayName("notifications")
  class NotificationStorage {

    private UUID recipient(String name) {
      UUID id = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(
                  id, TENANT, id + "@azalio.io", name, false,
                  Tenancy.UserStatus.ACTIVE, null, NOW),
              "hash", null, null));
      return id;
    }

    private Notifications.Notification to(UUID project, UUID user, String title, Instant at) {
      return Notifications.Notification.of(
          TENANT, project, user, Notifications.Kind.MENTION, title, "", "/matrix", at);
    }

    @Test
    @DisplayName("a notification round-trips, unread, with nothing delivered")
    void roundTrip() {
      UUID project = newProject();
      UUID vinayak = recipient("Vinayak");

      notificationRows.insert(List.of(to(project, vinayak, "Anand mentioned you", NOW)));

      List<Notifications.Notification> inbox = notificationRows.inbox(TENANT, vinayak, 10);
      assertEquals(1, inbox.size());
      assertEquals("Anand mentioned you", inbox.get(0).title());
      assertTrue(inbox.get(0).isUnread());
      // Null, and that is the honest record: nothing sent it anywhere.
      assertTrue(inbox.get(0).deliveredAt() == null);
      assertEquals(NOW, inbox.get(0).createdAt());
      assertEquals(1, notificationRows.unreadCount(TENANT, vinayak));
    }

    @Test
    @DisplayName("unread comes first, then newest — not simply newest")
    void unreadFirst() {
      UUID project = newProject();
      UUID vinayak = recipient("Vinayak");

      Notifications.Notification older = to(project, vinayak, "older, unread", NOW.minusSeconds(600));
      Notifications.Notification newer = to(project, vinayak, "newer", NOW);
      notificationRows.insert(List.of(older, newer));
      notificationRows.markRead(TENANT, vinayak, newer.id(), NOW);

      // Reading down an inbox should not mean scrolling past this morning's read item to find
      // last week's unread one.
      assertEquals("older, unread", notificationRows.inbox(TENANT, vinayak, 10).get(0).title());
    }

    @Test
    @DisplayName("somebody else cannot mark yours read")
    void markReadIsScopedToTheOwner() {
      UUID project = newProject();
      UUID vinayak = recipient("Vinayak");
      UUID bhavnish = recipient("Bhavnish");

      Notifications.Notification mine = to(project, vinayak, "for Vinayak", NOW);
      notificationRows.insert(List.of(mine));

      notificationRows.markRead(TENANT, bhavnish, mine.id(), NOW);

      assertEquals(1, notificationRows.unreadCount(TENANT, vinayak));
    }

    @Test
    @DisplayName("marking all read clears the count and leaves the rows")
    void markAllRead() {
      UUID project = newProject();
      UUID vinayak = recipient("Vinayak");
      notificationRows.insert(
          List.of(to(project, vinayak, "one", NOW), to(project, vinayak, "two", NOW)));

      notificationRows.markAllRead(TENANT, vinayak, NOW);

      assertEquals(0, notificationRows.unreadCount(TENANT, vinayak));
      assertEquals(2, notificationRows.inbox(TENANT, vinayak, 10).size());
    }

    @Test
    @DisplayName("delivery is recorded when a transport accepts it")
    void markDelivered() {
      UUID project = newProject();
      UUID vinayak = recipient("Vinayak");
      Notifications.Notification one = to(project, vinayak, "sent", NOW);
      notificationRows.insert(List.of(one));

      notificationRows.markDelivered(List.of(one.id()), NOW);

      assertEquals(NOW, notificationRows.inbox(TENANT, vinayak, 10).get(0).deliveredAt());
    }

    /** ON DELETE CASCADE. A message to nobody is not worth keeping — unlike what was said. */
    @Test
    @DisplayName("a notification goes with the account it was addressed to")
    void goesWithTheAccount() {
      UUID project = newProject();
      UUID leaver = recipient("Leaver");
      notificationRows.insert(List.of(to(project, leaver, "for the leaver", NOW)));

      jdbc.update("DELETE FROM users WHERE id = ?", leaver.toString());

      assertTrue(notificationRows.inbox(TENANT, leaver, 10).isEmpty());
    }

    @Test
    @DisplayName("one person cannot see another's inbox")
    void isolatesPeople() {
      UUID project = newProject();
      UUID vinayak = recipient("Vinayak");
      UUID bhavnish = recipient("Bhavnish");
      notificationRows.insert(List.of(to(project, vinayak, "for Vinayak", NOW)));

      assertTrue(notificationRows.inbox(TENANT, bhavnish, 10).isEmpty());
      assertEquals(1, notificationRows.inbox(TENANT, vinayak, 10).size());
    }
  }

  /** The work log, leave, settings and the reminder claim (V6). */
  @Nested
  @DisplayName("work log and leave")
  class WorkStorage {

    private UUID person(String name) {
      UUID id = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(id, TENANT, id + "@azalio.io", name, false,
                  Tenancy.UserStatus.ACTIVE, null, NOW),
              "hash", null, null));
      return id;
    }

    private UUID subModule(UUID projectId, String name) {
      UUID id = UUID.randomUUID();
      subModules.insert(
          new Modules.SubModule(id, projectId, "SBC", name, null, null, null, null, NOW));
      return id;
    }

    @Test
    @DisplayName("settings default until saved, then round-trip, leave types and days included")
    void settings() {
      UUID project = newProject();
      assertEquals(Work.DEFAULT_LEAVE_TYPES, workRows.settings(project).leaveTypes());

      workRows.saveSettings(
          new Work.Settings(project, true, new java.math.BigDecimal("9.50"), 3, 2,
              java.util.EnumSet.of(java.time.DayOfWeek.MONDAY, java.time.DayOfWeek.SATURDAY),
              false, List.of("Leave", "WFH")),
          "Paras", NOW);
      workRows.saveSettings(
          new Work.Settings(project, true, new java.math.BigDecimal("9.50"), 4, 2,
              java.util.EnumSet.of(java.time.DayOfWeek.MONDAY, java.time.DayOfWeek.SATURDAY),
              false, List.of("Leave", "WFH")),
          "Paras", NOW);
      Work.Settings read = workRows.settings(project);
      assertTrue(read.hoursRequired());
      assertEquals(0, new java.math.BigDecimal("9.5").compareTo(read.maxHoursPerDay()));
      assertEquals(4, read.editWindowDays());
      assertEquals("1,6", read.workingDaysWire());
      assertEquals(List.of("Leave", "WFH"), read.leaveTypes());
    }

    @Test
    @DisplayName("a log entry round-trips, updates, and arrives in the project read")
    void logs() {
      UUID project = newProject();
      UUID sm = subModule(project, "LOG_" + UUID.randomUUID().toString().substring(0, 6));
      UUID paras = person("Paras");
      LocalDate day = LocalDate.of(2027, 1, 13);
      UUID id = UUID.randomUUID();
      workRows.insertLog(
          new Work.Log(id, project, paras, sm, null, null, day, new java.math.BigDecimal("2.50"),
              "Rules", null, NOW, null));

      assertEquals(1, workRows.logsOn(project, paras, day).size());
      Work.Log read = workRows.findLog(project, id).orElseThrow();
      workRows.updateLog(read.edited(null, null, day.minusDays(1), null, "Rules, revised", "CIQ", NOW));
      Work.Log updated = workRows.findLog(project, id).orElseThrow();
      assertNull(updated.hours());
      assertEquals("CIQ", updated.blocker());
      assertEquals(day.minusDays(1), updated.workDate());
      assertEquals(NOW, updated.updatedAt());

      assertEquals(1, workRows.load(project, day.minusDays(30)).logs().size());
      assertTrue(workRows.load(project, day).logs().isEmpty());

      workRows.deleteLog(id);
      assertTrue(workRows.findLog(project, id).isEmpty());
    }

    @Test
    @DisplayName("the schema refuses hours out of range and inverted leave")
    void constraints() {
      UUID project = newProject();
      UUID sm = subModule(project, "CK_" + UUID.randomUUID().toString().substring(0, 6));
      UUID paras = person("Paras");
      assertThrows(
          Exception.class,
          () -> workRows.insertLog(
              new Work.Log(UUID.randomUUID(), project, paras, sm, null, null, LocalDate.of(2027, 1, 1),
                  new java.math.BigDecimal("30"), "Too long", null, NOW, null)));
      assertThrows(
          Exception.class,
          () -> workRows.insertLeave(
              new Work.Leave(UUID.randomUUID(), project, paras, LocalDate.of(2027, 1, 5),
                  LocalDate.of(2027, 1, 4), "Leave", false, "", "Paras", NOW)));
    }

    @Test
    @DisplayName("leave and holidays round-trip; overlap finds only that person's")
    void leave() {
      UUID project = newProject();
      UUID paras = person("Paras");
      UUID dhruv = person("Dhruv");
      LocalDate from = LocalDate.of(2027, 2, 1);
      workRows.insertLeave(
          new Work.Leave(UUID.randomUUID(), project, paras, from, from.plusDays(2), "Leave", false,
              "", "Paras", NOW));
      workRows.insertLeave(
          new Work.Leave(UUID.randomUUID(), project, null, from.plusDays(1), from.plusDays(1),
              "Holiday", false, "Republic day", "Paras", NOW));

      assertEquals(1, workRows.leaveOverlapping(project, paras, from.plusDays(2), from.plusDays(5)).size());
      assertTrue(workRows.leaveOverlapping(project, dhruv, from, from.plusDays(5)).isEmpty());
      List<Work.Leave> all = workRows.load(project, from).leave();
      assertEquals(2, all.size());
      assertEquals(1, all.stream().filter(Work.Leave::isHoliday).count());
      assertEquals(2, projects.load(TENANT, project).orElseThrow().work().leave().size());
    }

    @Test
    @DisplayName("a reminder is claimed once per due date")
    void reminderClaim() {
      UUID project = newProject();
      UUID id = UUID.randomUUID();
      LocalDate due = LocalDate.of(2027, 3, 1);
      ownerRows.insert(
          new Owners.Owner(id, project, Scope.SUB_MODULE, UUID.randomUUID(), null, person("Paras"),
              NOW, null, due, Owners.Status.NOT_STARTED, null, null, false));

      assertTrue(ownerRows.claimReminder(id, io.mtms.application.port.OwnerRepository.Reminder.DUE, due));
      assertFalse(ownerRows.claimReminder(id, io.mtms.application.port.OwnerRepository.Reminder.DUE, due));
      assertTrue(ownerRows.claimReminder(id, io.mtms.application.port.OwnerRepository.Reminder.OVERDUE, due));
      // A stale due date claims nothing.
      assertFalse(ownerRows.claimReminder(id, io.mtms.application.port.OwnerRepository.Reminder.DUE, due.minusDays(1)));
    }
  }

  @Nested
  @DisplayName("process stages")
  class ProcessStorage {

    private UUID subModule(UUID projectId, String name) {
      UUID id = UUID.randomUUID();
      subModules.insert(
          new Modules.SubModule(id, projectId, "SBC", name, null, null, null, null, NOW));
      return id;
    }

    private io.mtms.domain.model.Process.Stage stage(UUID projectId, String name, int order) {
      io.mtms.domain.model.Process.Stage stage =
          new io.mtms.domain.model.Process.Stage(
              UUID.randomUUID(), projectId, name, "", null, order, null, NOW);
      processRows.insertStage(stage);
      return stage;
    }

    @Test
    @DisplayName("stages round-trip in order; edits and archiving persist")
    void stages() {
      UUID project = newProject();
      var b = stage(project, "MOP generation", 1);
      var a = stage(project, "CIQ generation done", 0);
      assertEquals(
          List.of(a.id(), b.id()),
          processRows.stages(project).stream().map(io.mtms.domain.model.Process.Stage::id).toList());

      processRows.updateStage(b.edited("MOP done", "described", null).archived(NOW));
      var read = processRows.findStage(project, b.id()).orElseThrow();
      assertEquals("MOP done", read.name());
      assertEquals("described", read.description());
      assertTrue(read.isArchived());
      assertEquals(List.of(), read.columnKeys());

      processRows.updateStage(a.following(List.of("valid_lab", "valid_prod"), List.of("valid_lab")));
      assertEquals(
          List.of("valid_lab", "valid_prod"), processRows.findStage(project, a.id()).orElseThrow().columnKeys());
      processRows.updateStage(a.following(List.of(), List.of()));
      assertEquals(List.of(), processRows.findStage(project, a.id()).orElseThrow().columnKeys());
      assertEquals(List.of(a.id()),
          projects.load(TENANT, project).orElseThrow().process().activeStages().stream()
              .map(io.mtms.domain.model.Process.Stage::id).toList());
    }

    @Test
    @DisplayName("progress upserts on (sub-module, stage) and loads with the project")
    void progress() {
      UUID project = newProject();
      UUID sm = subModule(project, "PR_" + UUID.randomUUID().toString().substring(0, 6));
      var stage = stage(project, "Validation YAML", 0);
      var blank = io.mtms.domain.model.Process.Progress.blank(project, sm, stage.id());
      LocalDate planned = LocalDate.of(2027, 4, 1);
      processRows.saveProgress(
          blank.with(io.mtms.domain.model.Process.Status.IN_PROGRESS, planned, null, null, "", "Paras", NOW));
      processRows.saveProgress(
          blank.with(io.mtms.domain.model.Process.Status.DONE, planned, planned.plusDays(2), "Asha",
              "two days late", "Asha", NOW));

      var read = processRows.findProgress(sm, stage.id()).orElseThrow();
      assertEquals(io.mtms.domain.model.Process.Status.DONE, read.status());
      assertEquals(planned, read.plannedDate());
      assertEquals(planned.plusDays(2), read.doneDate());
      assertEquals("Asha", read.doneBy());
      assertEquals("two days late", read.note());
      assertEquals(2, read.daysLate(LocalDate.of(2027, 5, 1)));
      assertEquals(1, projects.load(TENANT, project).orElseThrow().process().progress().size());
    }

    @Test
    @DisplayName("the schema refuses unknown statuses; deleting a sub-module takes its progress")
    void constraints() {
      UUID project = newProject();
      UUID sm = subModule(project, "CK_" + UUID.randomUUID().toString().substring(0, 6));
      var stage = stage(project, "Execution YAML", 0);
      assertThrows(
          Exception.class,
          () -> jdbc.update(
              "INSERT INTO process_progress (id, project_id, sub_module_id, stage_id, status) VALUES (?,?,?,?,?)",
              UUID.randomUUID().toString(), project.toString(), sm.toString(), stage.id().toString(), "finished"));
      processRows.saveProgress(io.mtms.domain.model.Process.Progress.blank(project, sm, stage.id()));
      subModules.delete(sm);
      assertTrue(processRows.findProgress(sm, stage.id()).isEmpty());
    }

    @Test
    @DisplayName("renaming a sub-module is stored")
    void rename() {
      UUID project = newProject();
      UUID sm = subModule(project, "RN_" + UUID.randomUUID().toString().substring(0, 6));
      var before = subModules.find(project, sm).orElseThrow();
      subModules.update(
          new Modules.SubModule(sm, project, "SBC", "RENAMED_" + sm.toString().substring(0, 4), null,
              null, null, null, before.createdAt()));
      assertTrue(subModules.find(project, sm).orElseThrow().name().startsWith("RENAMED_"));
    }
  }

  @Nested
  @DisplayName("tickets")
  class TicketStorage {

    private UUID person(String name) {
      UUID id = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(
                  id, TENANT, id + "@azalio.io", name, false, Tenancy.UserStatus.ACTIVE, null, NOW),
              "hash", null, null));
      return id;
    }

    private UUID thread(UUID project, UUID by, String topic) {
      UUID id = UUID.randomUUID();
      discussionRows.insertThread(
          new Discussions.Thread(id, project, Scope.SUB_MODULE, UUID.randomUUID(), topic, by, "", NOW, null));
      return id;
    }

    private List<io.mtms.domain.model.Tickets.Stage> stages(UUID project) {
      var defaults = io.mtms.domain.model.Tickets.defaultStages(project, NOW);
      defaults.forEach(ticketRows::insertStage);
      return defaults;
    }

    @Test
    @DisplayName("a new thread reads as an unnumbered question; ticket fields save on the same row")
    void roundTrip() {
      UUID project = newProject();
      var stages = stages(project);
      UUID paras = person("Paras");
      UUID asha = person("Asha");
      UUID id = thread(project, paras, "Crash on load");

      var blank = ticketRows.find(project, id).orElseThrow();
      assertEquals(0, blank.number());
      assertEquals(io.mtms.domain.model.Tickets.Type.QUESTION, blank.type());
      assertEquals(1, ticketRows.nextNumber(project));

      var ticket =
          new io.mtms.domain.model.Tickets.Ticket(
              id, project, 1, io.mtms.domain.model.Tickets.Type.DEFECT, stages.get(2).id(), asha,
              "High", LocalDate.of(2027, 3, 1), NOW, null, null, "TMS-9", "42", "Staging test");
      ticketRows.saveTicket(ticket);
      assertEquals(ticket, ticketRows.find(project, id).orElseThrow());
      assertEquals(2, ticketRows.nextNumber(project));

      var delay =
          new io.mtms.domain.model.Tickets.Ticket(
              thread(project, paras, "Waiting"), project, 2, io.mtms.domain.model.Tickets.Type.DELAY,
              stages.get(0).id(), null, null, null, null, 5, "Dependency", null, null, null);
      ticketRows.saveTicket(delay);
      assertEquals(5, ticketRows.find(project, delay.threadId()).orElseThrow().delayDays());

      ticketRows.insertEvent(
          new io.mtms.domain.model.Tickets.Event(
              UUID.randomUUID(), project, id, io.mtms.domain.model.Tickets.EventKind.STAGE,
              stages.get(0).id(), stages.get(2).id(), "Open → Resolved", "Paras", NOW));
      var data = projects.load(TENANT, project).orElseThrow().tickets();
      assertEquals(4, data.stages().size());
      assertEquals(2, data.tickets().size());
      assertEquals(1, data.eventsOf(id).size());
      assertEquals(stages.get(2).id(), data.eventsOf(id).get(0).toStageId());
    }

    @Test
    @DisplayName("stages edit and archive; settings upsert and fall back to the defaults")
    void stagesAndSettings() {
      UUID project = newProject();
      var stages = stages(project);
      ticketRows.updateStage(stages.get(1).edited("Working", io.mtms.domain.model.Tickets.Category.ACTIVE).at(7).archived(NOW));
      var read = ticketRows.findStage(project, stages.get(1).id()).orElseThrow();
      assertEquals("Working", read.label());
      assertEquals(7, read.orderIndex());
      assertTrue(read.isArchived());

      assertEquals(io.mtms.domain.model.Tickets.DEFAULT_DELAY_CAUSES, ticketRows.settings(project).delayCauses());
      ticketRows.saveSettings(new io.mtms.domain.model.Tickets.Settings(project, List.of("Weather")), "Paras");
      ticketRows.saveSettings(new io.mtms.domain.model.Tickets.Settings(project, List.of("Weather", "Vendor")), "Paras");
      assertEquals(List.of("Weather", "Vendor"), ticketRows.settings(project).delayCauses());
    }

    @Test
    @DisplayName("the schema refuses unknown types, categories, severities and duplicate numbers")
    void constraints() {
      UUID project = newProject();
      stages(project);
      UUID paras = person("Paras");
      UUID a = thread(project, paras, "a");
      UUID b = thread(project, paras, "b");
      assertThrows(Exception.class,
          () -> jdbc.update("UPDATE threads SET type = 'bug' WHERE id = ?", a.toString()));
      assertThrows(Exception.class,
          () -> jdbc.update("UPDATE threads SET severity = 'Huge' WHERE id = ?", a.toString()));
      assertThrows(Exception.class,
          () -> jdbc.update("UPDATE threads SET delay_days = -1 WHERE id = ?", a.toString()));
      assertThrows(Exception.class,
          () -> jdbc.update(
              "INSERT INTO ticket_stages (id, project_id, label, category) VALUES (?, ?, 'X', 'done')",
              UUID.randomUUID().toString(), project.toString()));
      jdbc.update("UPDATE threads SET number = 1 WHERE id = ?", a.toString());
      assertThrows(Exception.class,
          () -> jdbc.update("UPDATE threads SET number = 1 WHERE id = ?", b.toString()));
    }

    @Test
    @DisplayName("deleting a stage leaves its tickets stageless; deleting a user unassigns")
    void foreignKeys() {
      UUID project = newProject();
      var stages = stages(project);
      UUID paras = person("Paras");
      UUID leaver = person("Leaver");
      UUID id = thread(project, paras, "x");
      ticketRows.saveTicket(
          new io.mtms.domain.model.Tickets.Ticket(
              id, project, 1, io.mtms.domain.model.Tickets.Type.ISSUE, stages.get(1).id(), leaver,
              null, null, null, null, null, null, null, null));
      jdbc.update("DELETE FROM ticket_stages WHERE id = ?", stages.get(1).id().toString());
      jdbc.update("DELETE FROM users WHERE id = ?", leaver.toString());
      var read = ticketRows.find(project, id).orElseThrow();
      assertNull(read.stageId());
      assertNull(read.assigneeId());
    }
  }

  @Nested
  @DisplayName("allocation and share requests")
  class AllocationStorage {

    private UUID seat() {
      UUID id = UUID.randomUUID();
      access.insertUser(
          new Tenancy.UserWithSecret(
              new Tenancy.User(
                  id, TENANT, "alloc-" + id.toString().substring(0, 8) + "@azalio.io", "Alloc "
                      + id.toString().substring(0, 4), false, Tenancy.UserStatus.ACTIVE, null, NOW),
              "", null, null));
      return id;
    }

    @Test
    @DisplayName("replace swaps one person's rows on one project and leaves the others")
    void replaceRows() {
      JdbcAllocationRepository rows = new JdbcAllocationRepository(jdbc);
      UUID person = seat();
      UUID alpha = newProject();
      UUID beta = newProject();
      LocalDate day = LocalDate.of(2027, 1, 4);
      rows.replace(TENANT, person, beta, List.of(
          new io.mtms.domain.model.Allocations.Allocation(
              UUID.randomUUID(), TENANT, person, beta, 30, day, null, "", "Olga", NOW)));
      rows.replace(TENANT, person, alpha, List.of(
          new io.mtms.domain.model.Allocations.Allocation(
              UUID.randomUUID(), TENANT, person, alpha, 50, day, day.plusDays(9), "until the drop",
              "Olga", NOW),
          new io.mtms.domain.model.Allocations.Allocation(
              UUID.randomUUID(), TENANT, person, alpha, 20, day.plusDays(10), null, "", "Olga", NOW)));
      rows.replace(TENANT, person, alpha, List.of(
          new io.mtms.domain.model.Allocations.Allocation(
              UUID.randomUUID(), TENANT, person, alpha, 40, day, null, "", "Pam", NOW)));

      List<io.mtms.domain.model.Allocations.Allocation> mine = rows.byUser(TENANT, person);
      assertEquals(2, mine.size());
      assertEquals(40, mine.stream().filter(r -> r.projectId().equals(alpha)).findFirst().orElseThrow().percent());
      assertNull(mine.get(0).toDate());
      assertEquals(NOW, mine.get(0).setAt());
      assertThrows(
          Exception.class,
          () -> rows.replace(TENANT, person, beta, List.of(
              new io.mtms.domain.model.Allocations.Allocation(
                  UUID.randomUUID(), TENANT, person, beta, 0, day, null, "", "Olga", NOW))));
    }

    @Test
    @DisplayName("a share request keeps who wants the time, how much and when")
    void shareColumns() {
      JdbcRequestRepository store = new JdbcRequestRepository(jdbc);
      UUID person = seat();
      UUID giving = newProject();
      UUID wanting = newProject();
      UUID id = UUID.randomUUID();
      store.insert(
          new io.mtms.domain.model.Requests.Request(
              id, TENANT, giving, io.mtms.domain.model.Requests.Kind.SHARE, person, "January",
              null,
              new io.mtms.domain.model.Requests.Share(
                  wanting, 30, LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 29)),
              io.mtms.domain.model.Requests.Status.OPEN, null, "Pam", NOW, null, null));

      io.mtms.domain.model.Requests.Request read = store.find(TENANT, id).orElseThrow();
      assertEquals(wanting, read.share().forProjectId());
      assertEquals(30, read.share().percent());
      assertEquals(LocalDate.of(2027, 1, 29), read.share().toDate());
      // Listed under both projects: asked of one, sent by the other.
      assertEquals(1, store.byProject(TENANT, giving).size());
      assertEquals(1, store.byProject(TENANT, wanting).size());
      assertEquals(0, store.openOn(TENANT, wanting));
      assertEquals(1, store.openOn(TENANT, giving));
    }
  }
}
