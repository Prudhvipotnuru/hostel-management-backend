-- A short label the owner uses to tell rooms apart: "AC", "Non-AC", "AC + balcony".
-- It is an identifier, not a billing input - nothing in the calculation reads it.
ALTER TABLE rooms ADD COLUMN IF NOT EXISTS note VARCHAR(120);
