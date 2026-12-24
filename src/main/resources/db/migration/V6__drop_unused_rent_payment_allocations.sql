-- Left over from the first architecture: payments were going to be linked to
-- rent records through this table, then the allocation moved into the query
-- (oldest-first) and nothing ever wrote here again.
--
-- An always-empty table called rent_payment_allocations reads as "allocations
-- are stored" to anyone opening the schema, which is the opposite of how the
-- ledger works.
DROP TABLE IF EXISTS rent_payment_allocations;
