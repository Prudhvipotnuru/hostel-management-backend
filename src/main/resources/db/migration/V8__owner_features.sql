-- The deal is with the owner, not the building: an owner who paid for a feature
-- keeps it when he opens a second hostel. So the grant moves to the owner.
--
-- No client data exists yet, so the hostel-scoped table is simply replaced.
DROP TABLE IF EXISTS hostel_features;

CREATE TABLE IF NOT EXISTS owner_features (
    owner_id    UUID        NOT NULL REFERENCES owners(id) ON DELETE CASCADE,
    feature_key VARCHAR(48) NOT NULL,
    granted_on  DATE        NOT NULL DEFAULT CURRENT_DATE,
    note        TEXT,
    PRIMARY KEY (owner_id, feature_key)
);
