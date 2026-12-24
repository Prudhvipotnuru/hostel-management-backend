-- A double-submitted payment is recorded once.
--
-- The client sends the same key for every retry of the same form, so a repeated
-- request finds the row it already created instead of adding a second payment.
-- NULL is allowed and never conflicts, so callers that send no key behave as before.
ALTER TABLE rent_payments ADD COLUMN IF NOT EXISTS idempotency_key UUID;

CREATE UNIQUE INDEX IF NOT EXISTS rent_payments_idempotency_key_idx
    ON rent_payments (idempotency_key);
