-- The reports ask "how much came in this month" and draw six months of
-- collections; both filter by payment_date inside one hostel, which had no
-- index - the only index was (hostel_id, resident_id).
CREATE INDEX IF NOT EXISTS rent_payments_hostel_date_idx
    ON rent_payments (hostel_id, payment_date);
