-- Daily work log, leave and holidays, and the per-project rules for both.
--
-- Assignments (V5) say who should be doing what, by when. These say what actually happened day
-- by day, and which days nobody was going to be working anyway — without the second, every
-- "nothing logged for three days" over a long weekend is a false alarm.

-- One row per project, and only once somebody changes a setting: a project without a row runs
-- on the defaults written here, which the application repeats in Work.Settings.defaults().
CREATE TABLE work_settings (
  project_id         CHAR(36)     NOT NULL PRIMARY KEY,
  hours_required     BOOLEAN      NOT NULL DEFAULT FALSE,
  max_hours_per_day  DECIMAL(4,2) NOT NULL DEFAULT 12.00,
  -- Days after the work date an entry can still be changed; after that it is a record.
  edit_window_days   INT          NOT NULL DEFAULT 7,
  -- Working days without an entry before an assignment is flagged as quiet.
  quiet_after_days   INT          NOT NULL DEFAULT 3,
  -- ISO day numbers, Monday = 1.
  working_days       VARCHAR(20)  NOT NULL DEFAULT '1,2,3,4,5',
  -- Whether members may record their own leave, or only people who assign work.
  self_leave         BOOLEAN      NOT NULL DEFAULT TRUE,
  leave_types        JSON         NOT NULL,
  updated_at         DATETIME(6)  NULL,
  updated_by         VARCHAR(160) NULL,
  CONSTRAINT work_settings_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT work_settings_hours_ck CHECK (max_hours_per_day > 0 AND max_hours_per_day <= 24),
  CONSTRAINT work_settings_window_ck CHECK (edit_window_days BETWEEN 0 AND 90),
  CONSTRAINT work_settings_quiet_ck CHECK (quiet_after_days BETWEEN 1 AND 30)
) ENGINE=InnoDB;

-- What one person did on one day, against one sub-module (or a sub-activity of it).
--
-- sub_module_id is kept even when a sub-activity is named, so the sub-module's timeline is one
-- indexed read rather than a join through sub_activities. A deleted sub-activity leaves the
-- entry on its sub-module rather than taking somebody's day with it.
CREATE TABLE work_logs (
  id              CHAR(36)      NOT NULL PRIMARY KEY,
  project_id      CHAR(36)      NOT NULL,
  user_id         CHAR(36)      NOT NULL,
  sub_module_id   CHAR(36)      NOT NULL,
  sub_activity_id CHAR(36)      NULL,
  -- The checklist step this work was towards, if any.
  step_entry_id   CHAR(36)      NULL,
  work_date       DATE          NOT NULL,
  -- Optional unless the project's settings require it.
  hours           DECIMAL(4,2)  NULL,
  summary         VARCHAR(1000) NOT NULL,
  blocker         VARCHAR(1000) NULL,
  created_at      DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at      DATETIME(6)   NULL,
  KEY work_logs_project_date_idx (project_id, work_date),
  KEY work_logs_user_date_idx (user_id, work_date),
  KEY work_logs_sub_module_idx (sub_module_id, work_date),
  CONSTRAINT work_logs_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT work_logs_user_fk FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT work_logs_sub_module_fk FOREIGN KEY (sub_module_id) REFERENCES sub_modules(id) ON DELETE CASCADE,
  CONSTRAINT work_logs_sub_activity_fk FOREIGN KEY (sub_activity_id) REFERENCES sub_activities(id) ON DELETE SET NULL,
  CONSTRAINT work_logs_step_fk FOREIGN KEY (step_entry_id) REFERENCES step_list_entries(id) ON DELETE SET NULL,
  CONSTRAINT work_logs_hours_ck CHECK (hours IS NULL OR (hours > 0 AND hours <= 24))
) ENGINE=InnoDB;

-- Leave for one person, or a holiday for the whole project when user_id is NULL.
--
-- leave_type is the text of one of the project's leave types at the time, not a reference: an
-- admin renaming "Comp-off" next year must not rewrite what last year's entries said.
CREATE TABLE leave_entries (
  id          CHAR(36)     NOT NULL PRIMARY KEY,
  project_id  CHAR(36)     NOT NULL,
  user_id     CHAR(36)     NULL,
  start_date  DATE         NOT NULL,
  end_date    DATE         NOT NULL,
  leave_type  VARCHAR(40)  NOT NULL,
  half_day    BOOLEAN      NOT NULL DEFAULT FALSE,
  note        VARCHAR(300) NOT NULL DEFAULT '',
  created_by  VARCHAR(160) NOT NULL,
  created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY leave_project_end_idx (project_id, end_date),
  KEY leave_user_idx (user_id, start_date),
  CONSTRAINT leave_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT leave_user_fk FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT leave_dates_ck CHECK (end_date >= start_date),
  CONSTRAINT leave_half_day_ck CHECK (half_day = FALSE OR start_date = end_date)
) ENGINE=InnoDB;

-- Due-date reminders. Each holds the due date a reminder was last sent for, so one is sent once
-- per due date: moving the date arms it again, and two servers running the job at the same
-- moment cannot both claim the same row (the claim is a conditional UPDATE).
ALTER TABLE owners
  ADD COLUMN reminded_due     DATE NULL,
  ADD COLUMN reminded_overdue DATE NULL;
