-- A resident can be billed by the month (cycles, proration) or by the day
-- (a short stay: days x daily rate, no cycles at all).
ALTER TABLE resident_rent_terms ADD COLUMN IF NOT EXISTS billing_mode VARCHAR(16) NOT NULL DEFAULT 'MONTHLY';
ALTER TABLE resident_rent_terms DROP CONSTRAINT IF EXISTS rent_terms_billing_mode_check;
ALTER TABLE resident_rent_terms ADD CONSTRAINT rent_terms_billing_mode_check
    CHECK (billing_mode IN ('MONTHLY', 'DAILY'));
