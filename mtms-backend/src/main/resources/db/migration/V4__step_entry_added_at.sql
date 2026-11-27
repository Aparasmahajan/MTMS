-- When a step was put on a checklist.
--
-- Step timing measures how long a step stayed outstanding, and until now it had to guess when
-- that started: the later of the checklist's creation and the step definition's. That still
-- overstated one case — a step defined long ago and added late to an old checklist read as
-- outstanding since whichever of the two was newer.
--
-- Nullable on purpose. Rows written before this migration have no honest value to backfill, and
-- inventing one would put a made-up date into a measurement; the timing code falls back to the
-- old estimate for them. Every entry written from now on carries the real time.
ALTER TABLE step_list_entries
  ADD COLUMN created_at DATETIME(6) NULL DEFAULT CURRENT_TIMESTAMP(6);

-- The column default fills new rows, but ADD COLUMN with a default also fills existing ones with
-- "now". Put those back to unknown.
UPDATE step_list_entries SET created_at = NULL;
