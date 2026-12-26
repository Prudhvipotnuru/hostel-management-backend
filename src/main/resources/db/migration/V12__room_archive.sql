-- A room created by mistake can be removed; one that has had residents is only
-- archived, so the bed allocations and rent history that point at it stay intact.
ALTER TABLE rooms ADD COLUMN IF NOT EXISTS archived_at TIMESTAMPTZ;
