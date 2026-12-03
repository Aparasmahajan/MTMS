-- Owners become assignments: who works on what, for which team, by when.
--
-- The table already allows several people per team on one module, sub-module or sub-activity
-- (one row each), so two developers on the same app is two rows. What it lacked was time: when
-- the work is meant to start, when it is due, and where it stands.
--
-- cascade_down marks a module-level assignment that also applies to every sub-module on that
-- module, including ones created later. The copies are ordinary rows of their own, so a
-- sub-module's dates can then move independently of the module's.

ALTER TABLE owners
  ADD COLUMN planned_start DATE        NULL,
  ADD COLUMN due_date      DATE        NULL,
  ADD COLUMN status        VARCHAR(16) NOT NULL DEFAULT 'not_started',
  ADD COLUMN started_at    DATETIME(6) NULL,
  ADD COLUMN finished_at   DATETIME(6) NULL,
  ADD COLUMN cascade_down  BOOLEAN     NOT NULL DEFAULT FALSE,
  ADD CONSTRAINT owners_status_ck CHECK (status IN ('not_started', 'active', 'done')),
  ADD CONSTRAINT owners_dates_ck CHECK (
    planned_start IS NULL OR due_date IS NULL OR due_date >= planned_start);

CREATE INDEX owners_user_due_idx ON owners (user_id, due_date);

-- Assigning people used to need module.edit. It has its own permission now, so every role that
-- could assign before keeps that ability.
UPDATE roles
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'assignment.manage')
 WHERE JSON_CONTAINS(permissions, '"module.edit"')
   AND NOT JSON_CONTAINS(permissions, '"assignment.manage"');
