-- Gives the standard roles Release mgr, DevOps and QA their permissions back, where they hold
-- none.
--
-- In production (2 Dec dump) all three were emptied on the Access screen on 21 Sept, so the four
-- people holding them could open their project but do nothing in it. This puts back what
-- Permissions.SEEDED_ROLES gives a new organisation.
--
-- Only a standard role (is_system) that still holds nothing is touched. A role an admin has
-- given anything to since keeps exactly what it has, and so does every custom role.
--
-- Developer is reset too. In production it held only View project and Create projects, so it
-- could make a project but not tick a deliverable. It goes back to the standard set wherever it
-- cannot update deliverables, which is the one thing a developer is for.

UPDATE roles
   SET permissions = JSON_ARRAY(
         'project.view', 'module.create', 'module.edit', 'module.clone', 'deliverable.update',
         'assignment.manage', 'prod.confirm', 'fni.date', 'fni.signoff', 'ticket.manage',
         'admin.audit.view'),
       description = 'Runs the release: modules, deliverables, assignments, prod confirmation and FNI sign-off.'
 WHERE `key` = 'release'
   AND is_system
   AND JSON_LENGTH(permissions) = 0;

UPDATE roles
   SET permissions = JSON_ARRAY('project.view', 'deliverable.update', 'prod.confirm')
 WHERE `key` = 'devops'
   AND is_system
   AND JSON_LENGTH(permissions) = 0;

UPDATE roles
   SET permissions = JSON_ARRAY('project.view', 'deliverable.update', 'ticket.manage'),
       description = 'As Developer, plus moving and assigning anybody''s ticket.'
 WHERE `key` = 'qa'
   AND is_system
   AND JSON_LENGTH(permissions) = 0;

UPDATE roles
   SET permissions = JSON_ARRAY('project.view', 'deliverable.update'),
       description = 'Updates deliverables; raises tickets and moves the ones assigned to them.'
 WHERE `key` = 'dev'
   AND is_system
   AND NOT JSON_CONTAINS(permissions, '"deliverable.update"');
