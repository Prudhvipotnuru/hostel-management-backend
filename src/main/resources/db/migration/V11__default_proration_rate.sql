-- Three rent defaults per hostel and per room:
--   monthly rent            - the month-based fee
--   proration rate          - per-day figure for a part month (defaults to monthly / 30)
--   daily rate              - per-day figure for a day-based stay
ALTER TABLE hostels ADD COLUMN IF NOT EXISTS default_proration_rate NUMERIC(12,2);
ALTER TABLE rooms   ADD COLUMN IF NOT EXISTS proration_rate NUMERIC(12,2);
