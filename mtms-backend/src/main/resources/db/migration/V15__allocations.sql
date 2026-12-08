-- Allocation: how much of a person's working time each project holds.
--
-- An admin says Dev is 20% on ALPHA and 30% on BETA; the other 50% is free, and another
-- project's admin can see that and use it, or ask for some of what a project holds (a `share`
-- request, below). Only admins and above see any of it.
--
-- A row is one person's share of one project over a run of days: from_date to to_date, or open
-- ended when to_date is NULL. One person's rows for one project never overlap; the application
-- rewrites them as a set (AllocationRepository.replace), splitting a row when a change covers
-- only part of it, so "50% until 31 Jan, then 20%" is two rows.
--
-- Two permission keys arrive with it, added to the three admin roles every organisation has:
-- `allocation.view` and `allocation.manage`. Admin holds every key, Sub-admin and Org admin all
-- but a few, so all three get both. Only roles by those keys, and only where missing.

CREATE TABLE allocations (
  id          CHAR(36)     NOT NULL PRIMARY KEY,
  tenant_id   CHAR(36)     NOT NULL,
  user_id     CHAR(36)     NOT NULL,
  project_id  CHAR(36)     NOT NULL,
  percent     INT          NOT NULL,
  from_date   DATE         NOT NULL,
  to_date     DATE         NULL,
  note        VARCHAR(300) NOT NULL DEFAULT '',
  set_by      VARCHAR(120) NOT NULL,
  set_at      DATETIME(6)  NOT NULL,
  KEY allocations_tenant_idx (tenant_id, user_id),
  KEY allocations_project_idx (project_id),
  CONSTRAINT allocations_tenant_fk FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE CASCADE,
  CONSTRAINT allocations_user_fk FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT allocations_project_fk FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE,
  CONSTRAINT allocations_percent_ck CHECK (percent BETWEEN 1 AND 100),
  CONSTRAINT allocations_dates_ck CHECK (to_date IS NULL OR to_date >= from_date)
) ENGINE=InnoDB;

-- A `share` request asks the project holding someone's time to give some of it to another:
-- "can ALPHA have 30% of Dev from 14 Dec to 31 Jan?". project_id stays the project asked (the
-- one giving); these say who wants it, how much and when. Accepting it moves the share.
ALTER TABLE resource_requests
  ADD COLUMN share_project_id CHAR(36) NULL AFTER due_date,
  ADD COLUMN share_percent    INT      NULL AFTER share_project_id,
  ADD COLUMN share_from       DATE     NULL AFTER share_percent,
  ADD COLUMN share_to         DATE     NULL AFTER share_from,
  ADD KEY resource_requests_share_idx (share_project_id),
  ADD CONSTRAINT resource_requests_share_fk FOREIGN KEY (share_project_id) REFERENCES projects(id) ON DELETE CASCADE;

UPDATE roles
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'allocation.view')
 WHERE `key` IN ('admin', 'subadmin', 'orgadmin')
   AND NOT JSON_CONTAINS(permissions, '"allocation.view"');

UPDATE roles
   SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'allocation.manage')
 WHERE `key` IN ('admin', 'subadmin', 'orgadmin')
   AND NOT JSON_CONTAINS(permissions, '"allocation.manage"');
