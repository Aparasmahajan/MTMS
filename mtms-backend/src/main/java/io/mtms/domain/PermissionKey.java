package io.mtms.domain;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The single vocabulary of authorisation, and nothing outside this enum
 * grants anything.
 *
 * <p>A port of {@code lib/shared/permissions.ts}. The wire form is dotted ({@code
 * project.view}) and an enum constant cannot be, so each constant carries its wire key.
 * There are deliberately no Jackson annotations here: this package depends on nothing, and
 * how a permission is written on the wire is the API layer's business. The conversion happens
 * once, in {@code api.dto}.
 *
 * <p>Parsing is total. {@link #fromWire} returns an {@link Optional} rather than throwing,
 * because an unrecognised key read back from a stored role is a permission we do not
 * understand and must therefore <em>not</em> grant. Silently dropping it is correct; throwing
 * would take down a request over a role somebody edited last year.
 *
 * <p>Note what is <em>not</em> here: creating an organisation. Every key below is granted by a
 * role inside one organisation, and an organisation's own admin may edit its roles. If
 * "create organisations" were one of these, any admin could grant it to themselves. That level
 * lives on {@code User.isSuperAdmin}, is set outside the application, and no screen turns it
 * on.
 */
public enum PermissionKey {
  PROJECT_VIEW("project.view", "View project"),
  PROJECT_CREATE("project.create", "Create projects"),
  PROJECT_MEMBERS_MANAGE("project.members.manage", "Manage members"),
  PROJECT_CONFIG("project.config", "Configure columns & stages"),
  MODULE_CREATE("module.create", "Create sub-modules"),
  MODULE_EDIT("module.edit", "Edit sub-module & sub-activities"),
  MODULE_CLONE("module.clone", "Clone from library"),
  DELIVERABLE_UPDATE("deliverable.update", "Update deliverable status"),
  ASSIGNMENT_MANAGE("assignment.manage", "Assign people & dates"),
  PROD_CONFIRM("prod.confirm", "Confirm loaded in prod"),
  FNI_DATE("fni.date", "Set FNI target date"),
  FNI_SIGNOFF("fni.signoff", "Mark FNI done — close sub-module"),
  TICKET_MANAGE("ticket.manage", "Move or assign any ticket"),
  ADMIN_USERS_MANAGE("admin.users.manage", "Manage users"),
  ADMIN_ROLES_MANAGE("admin.roles.manage", "Manage roles"),
  ADMIN_AUDIT_VIEW("admin.audit.view", "View audit log"),
  /**
   * The oversight screens: every project, every person, every request. Counts only when held
   * organisation-wide. Holding it organisation-wide also lets its holder give any role on a
   * single project, including that project's Admin role.
   */
  ORG_MONITOR("org.monitor", "See every project and person"),
  /** Raise requests to project administrators: release somebody, give them work, a note. */
  ORG_REQUEST("org.request", "Send requests to project admins"),
  /**
   * See how much of each person's time each project holds, and what is free. On a project it
   * shows that project's people with their shares elsewhere; held organisation-wide, everybody.
   */
  ALLOCATION_VIEW("allocation.view", "See people's allocation"),
  /**
   * Set this project's share of a person, out of their free time, and answer requests for a
   * share. Held organisation-wide it sets any project's, and may over-allocate on purpose.
   */
  ALLOCATION_MANAGE("allocation.manage", "Set people's allocation");

  private final String wire;
  private final String label;

  PermissionKey(String wire, String label) {
    this.wire = wire;
    this.label = label;
  }

  /** The dotted form used on the wire, in the database and in the TypeScript client. */
  public String wire() {
    return wire;
  }

  /** Human wording, shown on the Access screen and in denial messages. */
  public String label() {
    return label;
  }

  private static final Map<String, PermissionKey> BY_WIRE;

  static {
    Map<String, PermissionKey> byWire = new LinkedHashMap<>();
    for (PermissionKey key : values()) {
      byWire.put(key.wire, key);
    }
    BY_WIRE = Collections.unmodifiableMap(byWire);
  }

  /** Empty for anything unrecognised — an unknown key must not grant, and must not throw. */
  public static Optional<PermissionKey> fromWire(String wire) {
    return Optional.ofNullable(BY_WIRE.get(wire));
  }

  public static boolean isPermissionKey(String wire) {
    return BY_WIRE.containsKey(wire);
  }

  /**
   * The message a disabled control shows. Gating rather than hiding is the rule here — never
   * let a control fail silently, and never let one vanish without explanation.
   */
  public String deniedReason() {
    return "You do not have " + label.toLowerCase() + " (" + wire + ") in this project";
  }

  /** For an action that changes the whole organisation, where holding it on a project is not enough. */
  public String organisationDeniedReason() {
    return "You do not have " + label.toLowerCase() + " (" + wire + ") across the organisation";
  }

  /** Grouping drives the layout of the Access screen's permission grid. */
  public record Group(String label, List<PermissionKey> keys) {}

  public static final List<Group> GROUPS = List.of(
      new Group("Project", List.of(PROJECT_VIEW, PROJECT_CREATE, PROJECT_MEMBERS_MANAGE, PROJECT_CONFIG)),
      new Group(
          "Sub-module",
          List.of(MODULE_CREATE, MODULE_EDIT, MODULE_CLONE, DELIVERABLE_UPDATE, ASSIGNMENT_MANAGE)),
      new Group("Sign-off", List.of(PROD_CONFIRM, FNI_DATE, FNI_SIGNOFF)),
      new Group("Tickets", List.of(TICKET_MANAGE)),
      new Group("Administration", List.of(ADMIN_USERS_MANAGE, ADMIN_ROLES_MANAGE, ADMIN_AUDIT_VIEW)),
      new Group("Organisation", List.of(ORG_MONITOR, ORG_REQUEST)),
      new Group("Allocation", List.of(ALLOCATION_VIEW, ALLOCATION_MANAGE)));

  /**
   * What the Org admin role holds: the company owner works in every project and runs its people,
   * so everything except editing role definitions, which stays with Admin. Set once for the
   * whole organisation; it covers every project, including ones created later.
   */
  public static final Set<PermissionKey> ORG_ADMIN =
      Collections.unmodifiableSet(EnumSet.complementOf(EnumSet.of(ADMIN_ROLES_MANAGE)));

  /**
   * What a platform super admin holds in every organisation, whether or not they have a role
   * there: they can see everything and send requests. Changing the work still needs a role.
   */
  public static final Set<PermissionKey> SUPER_ADMIN_OVERSIGHT =
      Collections.unmodifiableSet(
          EnumSet.of(PROJECT_VIEW, ADMIN_AUDIT_VIEW, ORG_MONITOR, ORG_REQUEST, ALLOCATION_VIEW));
}
