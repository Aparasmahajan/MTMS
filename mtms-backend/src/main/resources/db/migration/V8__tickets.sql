-- Tickets: discussions become trackable, and defects become one kind of ticket.
--
-- A ticket is a thread with a type, a stage, an assignee and dates. The thread and its comments
-- stay where they were; the ticket fields are columns on the same row, so every topic ever
-- raised is already a ticket (a "question", open) after this runs.

-- Stages are per project and configurable. The category says what a stage means: work not
-- started (open), being worked (active), or finished (closed). Closing a ticket stamps
-- resolved_at; reopening clears it.
CREATE TABLE ticket_stages (
  id           CHAR(36)    NOT NULL PRIMARY KEY,
  project_id   CHAR(36)    NOT NULL,
  label        VARCHAR(60) NOT NULL,
  category     VARCHAR(8)  NOT NULL,
  order_index  INT         NOT NULL DEFAULT 0,
  archived_at  DATETIME(6) NULL,
  created_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY ticket_stages_project_idx (project_id, order_index),
  CONSTRAINT ticket_stages_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT ticket_stages_category_ck CHECK (category IN ('open', 'active', 'closed'))
) ENGINE=InnoDB;

-- Per-project ticket settings. One row, defaults until an admin changes something.
CREATE TABLE ticket_settings (
  project_id    CHAR(36)     NOT NULL PRIMARY KEY,
  delay_causes  JSON         NOT NULL,
  updated_at    DATETIME(6)  NULL,
  updated_by    VARCHAR(160) NULL,
  CONSTRAINT ticket_settings_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE
) ENGINE=InnoDB;

ALTER TABLE threads
  ADD COLUMN number           INT          NULL,
  ADD COLUMN type             VARCHAR(16)  NOT NULL DEFAULT 'question',
  ADD COLUMN stage_id         CHAR(36)     NULL,
  ADD COLUMN assignee_id      CHAR(36)     NULL,
  ADD COLUMN severity         VARCHAR(8)   NULL,
  ADD COLUMN due_date         DATE         NULL,
  ADD COLUMN resolved_at      DATETIME(6)  NULL,
  ADD COLUMN delay_days       INT          NULL,
  ADD COLUMN cause            VARCHAR(80)  NULL,
  ADD COLUMN ticket_key       VARCHAR(40)  NULL,
  ADD COLUMN child_req_id     VARCHAR(20)  NULL,
  ADD COLUMN phase            VARCHAR(40)  NULL,
  -- The defect this ticket was copied from, so the copy can be checked before `defects` goes.
  ADD COLUMN legacy_defect_id CHAR(36)     NULL,
  ADD CONSTRAINT threads_type_ck CHECK (type IN ('question', 'issue', 'delay', 'redesign', 'defect')),
  ADD CONSTRAINT threads_severity_ck CHECK (severity IS NULL OR severity IN ('High', 'Med', 'Low')),
  ADD CONSTRAINT threads_delay_ck CHECK (delay_days IS NULL OR delay_days BETWEEN 0 AND 3650),
  ADD CONSTRAINT threads_stage_fk FOREIGN KEY (stage_id) REFERENCES ticket_stages(id) ON DELETE SET NULL,
  ADD CONSTRAINT threads_assignee_fk FOREIGN KEY (assignee_id) REFERENCES users(id) ON DELETE SET NULL,
  ADD UNIQUE KEY threads_number_idx (project_id, number),
  ADD KEY threads_assignee_idx (assignee_id);

-- Every stage change, assignment and edit. Time in a stage is measured from these.
CREATE TABLE ticket_events (
  id             CHAR(36)     NOT NULL PRIMARY KEY,
  project_id     CHAR(36)     NOT NULL,
  thread_id      CHAR(36)     NOT NULL,
  kind           VARCHAR(16)  NOT NULL,
  from_stage_id  CHAR(36)     NULL,
  to_stage_id    CHAR(36)     NULL,
  what           VARCHAR(300) NOT NULL DEFAULT '',
  by_name        VARCHAR(160) NULL,
  at             DATETIME(6)  NOT NULL,
  KEY ticket_events_thread_idx (thread_id, at),
  KEY ticket_events_project_idx (project_id),
  CONSTRAINT ticket_events_thread_fk FOREIGN KEY (thread_id) REFERENCES threads(id) ON DELETE CASCADE,
  CONSTRAINT ticket_events_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT ticket_events_kind_ck CHECK (kind IN ('created', 'stage', 'assign', 'edit'))
) ENGINE=InnoDB;

-- The default stages, for every project that exists now. Projects created later get them when
-- they are created.
INSERT INTO ticket_stages (id, project_id, label, category, order_index)
SELECT UUID(), p.id, s.label, s.category, s.ord
  FROM projects p
  CROSS JOIN (
    SELECT 'Open' AS label, 'open' AS category, 0 AS ord
    UNION ALL SELECT 'In progress', 'active', 1
    UNION ALL SELECT 'Resolved', 'closed', 2
    UNION ALL SELECT 'Won''t fix', 'closed', 3
  ) s;

-- Every existing topic becomes an open question; a closed (archived) one is resolved.
UPDATE threads t
  JOIN ticket_stages s ON s.project_id = t.project_id
                      AND s.label = IF(t.archived_at IS NULL, 'Open', 'Resolved')
   SET t.stage_id = s.id,
       t.resolved_at = t.archived_at;

-- Every defect becomes a defect ticket on its sub-module. Status maps to stage; the person who
-- raised it and the assignee are matched to an account by display name where one matches.
INSERT INTO threads (
  id, project_id, scope_type, scope_id, topic, created_by, created_at,
  type, stage_id, assignee_id, severity, ticket_key, child_req_id, phase, resolved_at,
  legacy_defect_id
)
SELECT UUID(),
       d.project_id,
       'sub_module',
       d.sub_module_id,
       LEFT(d.description, 240),
       (SELECT u.id FROM users u JOIN projects p ON p.tenant_id = u.tenant_id
         WHERE p.id = d.project_id AND u.display_name = d.raised_by ORDER BY u.created_at LIMIT 1),
       d.created_at,
       'defect',
       (SELECT s.id FROM ticket_stages s
         WHERE s.project_id = d.project_id
           AND s.label = CASE d.status WHEN 'Open' THEN 'Open'
                                       WHEN 'Investigating' THEN 'In progress'
                                       ELSE 'Resolved' END),
       (SELECT u.id FROM users u JOIN projects p ON p.tenant_id = u.tenant_id
         WHERE p.id = d.project_id AND d.assignee IS NOT NULL AND u.display_name = d.assignee
         ORDER BY u.created_at LIMIT 1),
       d.severity,
       NULLIF(d.ticket_key, ''),
       NULLIF(d.child_req_id, ''),
       d.phase,
       IF(d.status = 'Fixed', d.created_at, NULL),
       d.id
  FROM defects d;

-- The defect's full description as the ticket's first comment, with any name that matched
-- nobody kept in the text rather than lost.
INSERT INTO thread_comments (id, thread_id, author_id, body, created_at)
SELECT UUID(),
       t.id,
       t.created_by,
       CONCAT(
         d.description,
         IF(t.created_by IS NULL, CONCAT(CHAR(10), CHAR(10), 'Raised by ', d.raised_by), ''),
         IF(t.assignee_id IS NULL AND d.assignee IS NOT NULL AND d.assignee <> '',
            CONCAT(CHAR(10), 'Assignee (not matched to an account): ', d.assignee), '')),
       d.created_at
  FROM threads t
  JOIN defects d ON d.id = t.legacy_defect_id;

-- Ticket numbers, per project, in the order things were raised.
UPDATE threads t
  JOIN (SELECT id, ROW_NUMBER() OVER (PARTITION BY project_id ORDER BY created_at, id) AS n
          FROM threads) x ON x.id = t.id
   SET t.number = x.n;

-- One "created" event per ticket, so time in the first stage has a start.
INSERT INTO ticket_events (id, project_id, thread_id, kind, from_stage_id, to_stage_id, what, by_name, at)
SELECT UUID(), t.project_id, t.id, 'created', NULL, t.stage_id,
       IF(t.legacy_defect_id IS NULL, 'raised', 'copied from defects'), NULL, t.created_at
  FROM threads t;

-- Permissions. ticket.manage moves or assigns anybody's ticket; the roles that could assign
-- defects get it. Opening and commenting needs only project.view, so the defect.* keys go.
UPDATE roles
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'ticket.manage')
 WHERE JSON_CONTAINS(permissions, '"defect.assign"')
   AND NOT JSON_CONTAINS(permissions, '"ticket.manage"');

UPDATE roles r
   SET r.permissions = (
         SELECT COALESCE(JSON_ARRAYAGG(j.k), JSON_ARRAY())
           FROM JSON_TABLE(r.permissions, '$[*]' COLUMNS (k VARCHAR(64) PATH '$')) j
          WHERE j.k NOT IN ('defect.create', 'defect.transition', 'defect.assign'))
 WHERE JSON_SEARCH(r.permissions, 'one', 'defect.%') IS NOT NULL;

-- `defects` is kept, untouched, for one release so the copy can be checked. It is no longer
-- read or written.
