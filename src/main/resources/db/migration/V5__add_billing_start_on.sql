-- When the system starts charging, which is not always when the resident joined.
-- A resident migrated from a paper register keeps their real joined_on (shown on
-- the profile) while billing starts at the cutover date, so the app does not
-- invent years of charges for a period it never observed.
ALTER TABLE residents ADD COLUMN billing_start_on date;
UPDATE residents SET billing_start_on = joined_on;

-- An opening balance is a charge the app did not compute, so the ledger needs a
-- fourth type. Dropped by name first because the constraint was created inline.
ALTER TABLE rent_records DROP CONSTRAINT IF EXISTS rent_records_record_type_check;
ALTER TABLE rent_records ADD CONSTRAINT rent_records_record_type_check
    CHECK (record_type IN ('PRORATION', 'CYCLE_RENT', 'ADJUSTMENT', 'OPENING_BALANCE'));

-- An opening balance is a point in time, not a billing period, so it carries
-- period_start = period_end. Every other record type keeps the strict rule.
ALTER TABLE rent_records DROP CONSTRAINT IF EXISTS rent_records_period_check;
ALTER TABLE rent_records ADD CONSTRAINT rent_records_period_check
    CHECK (period_end > period_start OR record_type = 'OPENING_BALANCE');
