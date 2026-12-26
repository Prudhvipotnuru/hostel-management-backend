-- V2 put a UNIQUE index on residents.phone_number across the whole system, on
-- top of V1's UNIQUE (hostel_id, phone_number). That made one hostel's resident
-- block the same phone number in every other hostel - including another owner's.
-- A phone number belongs to a resident of one hostel, so the per-hostel
-- constraint is the one that should decide.
DROP INDEX IF EXISTS residents_phone_number_global_unique;
