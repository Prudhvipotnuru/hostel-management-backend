-- Balance queries filter payments by hostel and group by resident. Without an
-- index on hostel_id those aggregates fall back to a sequential scan of every
-- tenant's payments, which is the cost the tenant-scoped queries were meant to
-- avoid. The composite index also serves the resident_id grouping and join.
CREATE INDEX IF NOT EXISTS rent_payments_hostel_resident_idx
    ON rent_payments (hostel_id, resident_id);
