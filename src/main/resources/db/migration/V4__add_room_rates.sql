-- Rooms can carry their own rent instead of inheriting the hostel default.
-- NULL means "use the hostel's default", so existing rooms keep working.
ALTER TABLE rooms
    ADD COLUMN monthly_rent NUMERIC(12,2)
        CHECK (monthly_rent IS NULL OR monthly_rent >= 0),
    ADD COLUMN daily_rate NUMERIC(12,2)
        CHECK (daily_rate IS NULL OR daily_rate >= 0);
