-- A process stage can follow deliverable columns instead of being marked by hand.
--
-- column_keys is the comma-separated list of deliverable column keys the stage follows. Empty
-- means the stage is marked by hand, as before. Otherwise the stage's status is read off those
-- cells every time it is shown — in progress once any has moved, done once every required one is
-- done or marked not required — so the Pipeline, which places each sub-module by its stages,
-- moves on its own as work is recorded.
--
-- optional_column_keys is the part of column_keys that is not required for the stage: those
-- cells can move it to in progress, but it is done without them.
--
-- Nothing is linked here. Which columns a stage follows is the project admin's choice, made and
-- changed on the Configure screen.
ALTER TABLE process_stages
  ADD COLUMN column_keys VARCHAR(1000) NOT NULL DEFAULT '',
  ADD COLUMN optional_column_keys VARCHAR(1000) NOT NULL DEFAULT '';
