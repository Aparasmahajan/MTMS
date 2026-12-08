-- Requests: the Org admin asking a project's admins for something, tracked.
--
-- A request belongs to one project and has a kind: release (free this person from the project),
-- assign (give this person work here) or note (a plain comment). It moves open → accepted or
-- declined → done, each move stamped with who and when, and carries a reply thread.
--
-- A request changes nothing by itself. Accepting a release does not take anybody off anything:
-- the project admin does that as they would today, then marks the request done. It is a
-- conversation, not a hidden switch.
--
-- Names are stored as text beside the ids, like everywhere else in this schema, so a request
-- reads the same after somebody leaves. Renaming a person rewrites them (see
-- AccessRepository.rewriteRecordedName).

CREATE TABLE resource_requests (
  id               CHAR(36)      NOT NULL PRIMARY KEY,
  tenant_id        CHAR(36)      NOT NULL,
  project_id       CHAR(36)      NOT NULL,
  -- release | assign | note. Application-level, like notification kinds.
  kind             VARCHAR(16)   NOT NULL,
  -- The person a release or assign is about. Null for a note, or once the seat is gone.
  subject_user_id  CHAR(36)      NULL,
  note             VARCHAR(2000) NOT NULL,
  -- By when, if the raiser said.
  due_date         DATE          NULL,
  -- open | accepted | declined | done
  status           VARCHAR(16)   NOT NULL DEFAULT 'open',
  raised_by_id     CHAR(36)      NULL,
  raised_by        VARCHAR(120)  NOT NULL,
  raised_at        DATETIME(6)   NOT NULL,
  status_by        VARCHAR(120)  NULL,
  status_at        DATETIME(6)   NULL,
  KEY resource_requests_tenant_idx (tenant_id, status, raised_at),
  KEY resource_requests_project_idx (project_id, status),
  CONSTRAINT resource_requests_tenant_fk FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE,
  CONSTRAINT resource_requests_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT resource_requests_subject_fk FOREIGN KEY (subject_user_id) REFERENCES users(id) ON DELETE SET NULL,
  CONSTRAINT resource_requests_raiser_fk FOREIGN KEY (raised_by_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE resource_request_comments (
  id          CHAR(36)      NOT NULL PRIMARY KEY,
  request_id  CHAR(36)      NOT NULL,
  author_id   CHAR(36)      NULL,
  author      VARCHAR(120)  NOT NULL,
  body        VARCHAR(2000) NOT NULL,
  created_at  DATETIME(6)   NOT NULL,
  KEY resource_request_comments_idx (request_id, created_at),
  CONSTRAINT resource_request_comments_request_fk FOREIGN KEY (request_id) REFERENCES resource_requests(id) ON DELETE CASCADE,
  CONSTRAINT resource_request_comments_author_fk FOREIGN KEY (author_id) REFERENCES users(id) ON DELETE SET NULL
) ENGINE=InnoDB;
