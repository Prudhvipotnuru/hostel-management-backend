-- Which optional features a hostel has been sold.
--
-- The row IS the grant: present means allowed, absent means not. Rows are
-- inserted by hand when a deal is agreed, so there is no write endpoint and no
-- owner-facing switch - the set of features is part of the deal, not a setting.
CREATE TABLE IF NOT EXISTS hostel_features (
    hostel_id   UUID        NOT NULL REFERENCES hostels(id) ON DELETE CASCADE,
    feature_key VARCHAR(48) NOT NULL,
    granted_on  DATE        NOT NULL DEFAULT CURRENT_DATE,
    note        TEXT,
    PRIMARY KEY (hostel_id, feature_key)
);
