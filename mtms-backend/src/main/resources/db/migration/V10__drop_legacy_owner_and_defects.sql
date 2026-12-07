-- Removes what the team assignments (V5) and tickets (V8) replaced.
--
-- Nothing reads or writes any of this any more:
--   * `defects`: every row was copied into `threads` as a ticket of type "defect" by V8.
--   * `threads.legacy_defect_id`: pointed back at that copy so it could be checked; with the
--     table gone it points at nothing.
--   * `sub_modules.owner`: the typed-in owner name, replaced by assignments to real accounts.
--   * the "owners" list on the Configure screen: the names that column was picked from.
--
-- This deletes data for good. Take a backup before running it on a database that matters.

DROP TABLE defects;

ALTER TABLE threads DROP COLUMN legacy_defect_id;

ALTER TABLE sub_modules DROP COLUMN owner;

DELETE FROM project_config_entries WHERE list = 'owners';

ALTER TABLE project_config_entries
  DROP CHECK project_config_list_ck,
  ADD CONSTRAINT project_config_list_ck CHECK (list IN ('stages', 'link_types'));
