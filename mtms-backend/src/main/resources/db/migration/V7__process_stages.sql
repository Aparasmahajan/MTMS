-- Process stages: the milestones every sub-module goes through, defined per project by its admin.
--
-- Not a checklist. A checklist is attached by hand, list by list, and is about whether each
-- step happened. A process stage exists on every sub-module of the project automatically, and
-- carries dates: when it is planned, when it was actually done, and by whom — so a stage that is
-- late can be seen as late.
--
-- role_id is the team that marks the stage (an SME marking "requirement done", say). NULL means
-- anybody working on the sub-module.
CREATE TABLE process_stages (
  id           CHAR(36)     NOT NULL PRIMARY KEY,
  project_id   CHAR(36)     NOT NULL,
  name         VARCHAR(80)  NOT NULL,
  description  VARCHAR(300) NOT NULL DEFAULT '',
  role_id      CHAR(36)     NULL,
  order_index  INT          NOT NULL DEFAULT 0,
  archived_at  DATETIME(6)  NULL,
  created_at   DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY process_stages_project_idx (project_id, order_index),
  CONSTRAINT process_stages_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT process_stages_role_fk FOREIGN KEY (role_id) REFERENCES roles(id) ON DELETE SET NULL
) ENGINE=InnoDB;

-- Where one sub-module stands on one stage. A missing row is "not started, nothing planned".
CREATE TABLE process_progress (
  id             CHAR(36)     NOT NULL PRIMARY KEY,
  project_id     CHAR(36)     NOT NULL,
  sub_module_id  CHAR(36)     NOT NULL,
  stage_id       CHAR(36)     NOT NULL,
  status         VARCHAR(16)  NOT NULL DEFAULT 'not_started',
  planned_date   DATE         NULL,
  done_date      DATE         NULL,
  done_by        VARCHAR(160) NULL,
  note           VARCHAR(500) NOT NULL DEFAULT '',
  updated_by     VARCHAR(160) NULL,
  updated_at     DATETIME(6)  NULL,
  UNIQUE KEY process_progress_identity_idx (sub_module_id, stage_id),
  KEY process_progress_project_idx (project_id),
  CONSTRAINT process_progress_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT process_progress_sub_module_fk FOREIGN KEY (sub_module_id) REFERENCES sub_modules(id) ON DELETE CASCADE,
  CONSTRAINT process_progress_stage_fk FOREIGN KEY (stage_id) REFERENCES process_stages(id) ON DELETE CASCADE,
  CONSTRAINT process_progress_status_ck CHECK (status IN ('not_started', 'in_progress', 'done', 'skipped'))
) ENGINE=InnoDB;

-- CR_AUTOMATION's stages, as its team named them. Only that project gets them; every other
-- project starts with none, and its admin adds its own on the Configure screen. They are
-- ordinary rows from here on: rename, reorder, give a team or archive them there.
INSERT INTO process_stages (id, project_id, name, description, order_index)
SELECT UUID(), p.id, s.name, s.description, s.ord
  FROM projects p
  CROSS JOIN (
    SELECT 'Requirement done by SME' AS name, 'The SME has written the requirement up' AS description, 0 AS ord
    UNION ALL SELECT 'Requirement clear to developer', 'The developer has understood it and has no open questions', 1
    UNION ALL SELECT 'Development started', '', 2
    UNION ALL SELECT 'CIQ generation done', '', 3
    UNION ALL SELECT 'Validation YAML', '', 4
    UNION ALL SELECT 'MOP generation', '', 5
    UNION ALL SELECT 'Execution YAML', '', 6
  ) s
 WHERE p.`key` = 'CR_AUTOMATION';
