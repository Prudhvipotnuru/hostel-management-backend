-- A refund of unused rent is a negative payment: every balance simply sums the
-- column, so nothing else has to change.
ALTER TABLE rent_payments DROP CONSTRAINT IF EXISTS rent_payments_amount_check;
ALTER TABLE rent_payments ADD CONSTRAINT rent_payments_amount_check CHECK (amount <> 0);

-- a deposit used against rent dues is a payment like any other
ALTER TABLE rent_payments DROP CONSTRAINT IF EXISTS rent_payments_method_check;
ALTER TABLE rent_payments ADD CONSTRAINT rent_payments_method_check
    CHECK (method IN ('CASH', 'UPI', 'BANK_TRANSFER', 'DEPOSIT'));
