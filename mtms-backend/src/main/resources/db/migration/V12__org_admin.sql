-- The Org admin: the company owner, above the project admins.
--
-- Two permission keys arrive with this release: `org.monitor` (see every project, person and
-- request) and `org.request` (send requests to project admins). Keys live in the roles' JSON, so
-- the schema does not change. What changes is the roles every organisation already has:
--
--   * Admin holds every key, so it gets both.
--   * Sub-admin does not. Oversight belongs to the owner, not to a delegate.
--   * A new seeded role, Org admin: the company owner. Everything except editing role
--     definitions, which stays with Admin. Given once for the whole organisation, it covers every
--     project, including ones created later.
--
-- Roles are editable per organisation, so this only touches the admin role by its key, and
-- only adds what is missing. An organisation that already has a role keyed `orgadmin` keeps it.

UPDATE roles
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'org.monitor')
 WHERE `key` = 'admin'
   AND NOT JSON_CONTAINS(permissions, '"org.monitor"');

UPDATE roles
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'org.request')
 WHERE `key` = 'admin'
   AND NOT JSON_CONTAINS(permissions, '"org.request"');

INSERT INTO roles (id, tenant_id, `key`, name, note, description, is_system, permissions)
SELECT UUID(), t.id, 'orgadmin', 'Org admin', 'company owner',
       'Everything in the organisation except editing roles: works in every project, sees every person and request, invites people and gives them roles, sends requests to project admins.',
       TRUE,
       JSON_ARRAY('project.view', 'project.create', 'project.members.manage', 'project.config',
                  'module.create', 'module.edit', 'module.clone', 'deliverable.update',
                  'assignment.manage', 'prod.confirm', 'fni.date', 'fni.signoff',
                  'ticket.manage', 'admin.users.manage', 'admin.audit.view', 'org.monitor',
                  'org.request')
  FROM tenants t
 WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.tenant_id = t.id AND r.`key` = 'orgadmin');
