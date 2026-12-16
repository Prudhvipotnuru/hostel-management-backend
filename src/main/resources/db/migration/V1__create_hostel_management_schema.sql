CREATE TABLE owners (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    full_name VARCHAR(160) NOT NULL,
    email VARCHAR(320),
    phone_number VARCHAR(32),
    password_hash VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT owners_email_or_phone_required CHECK (email IS NOT NULL OR phone_number IS NOT NULL),
    CONSTRAINT owners_email_unique UNIQUE (email),
    CONSTRAINT owners_phone_unique UNIQUE (phone_number)
);

CREATE TABLE hostels (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id UUID NOT NULL REFERENCES owners(id),
    name VARCHAR(160) NOT NULL,
    address TEXT,
    currency CHAR(3) NOT NULL DEFAULT 'INR',
    time_zone VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata',
    default_monthly_rent NUMERIC(12,2) CHECK (default_monthly_rent IS NULL OR default_monthly_rent >= 0),
    default_daily_rate NUMERIC(12,2) CHECK (default_daily_rate IS NULL OR default_daily_rate >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT hostels_id_owner_unique UNIQUE (id, owner_id)
);
CREATE INDEX hostels_owner_id_idx ON hostels(owner_id);

CREATE TABLE rooms (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL REFERENCES hostels(id),
    room_number VARCHAR(40) NOT NULL,
    floor_label VARCHAR(40),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT rooms_hostel_room_number_unique UNIQUE (hostel_id, room_number),
    CONSTRAINT rooms_id_hostel_unique UNIQUE (id, hostel_id)
);

CREATE TABLE beds (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL,
    room_id UUID NOT NULL,
    bed_label VARCHAR(40) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE' CHECK (status IN ('AVAILABLE', 'MAINTENANCE', 'INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT beds_room_hostel_fk FOREIGN KEY (room_id, hostel_id) REFERENCES rooms(id, hostel_id),
    CONSTRAINT beds_room_label_unique UNIQUE (room_id, bed_label),
    CONSTRAINT beds_id_hostel_unique UNIQUE (id, hostel_id)
);

CREATE TABLE residents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL REFERENCES hostels(id),
    full_name VARCHAR(160) NOT NULL,
    phone_number VARCHAR(32) NOT NULL,
    email VARCHAR(320),
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CHECKED_OUT')),
    joined_on DATE NOT NULL,
    checked_out_on DATE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT residents_hostel_phone_unique UNIQUE (hostel_id, phone_number),
    CONSTRAINT residents_id_hostel_unique UNIQUE (id, hostel_id),
    CONSTRAINT residents_checkout_after_join_check CHECK (checked_out_on IS NULL OR checked_out_on >= joined_on)
);
CREATE INDEX residents_hostel_status_idx ON residents(hostel_id, status);

CREATE TABLE resident_rent_terms (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL,
    resident_id UUID NOT NULL,
    monthly_rent NUMERIC(12,2) NOT NULL CHECK (monthly_rent >= 0),
    daily_rate NUMERIC(12,2) NOT NULL CHECK (daily_rate >= 0),
    billing_method VARCHAR(24) NOT NULL CHECK (billing_method IN ('JOINING_DATE', 'FIRST_OF_MONTH', 'CUSTOM_DAY')),
    cycle_day SMALLINT NOT NULL CHECK (cycle_day BETWEEN 1 AND 31),
    effective_from DATE NOT NULL,
    effective_to DATE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT rent_terms_resident_hostel_fk FOREIGN KEY (resident_id, hostel_id) REFERENCES residents(id, hostel_id),
    CONSTRAINT rent_terms_effective_range_check CHECK (effective_to IS NULL OR effective_to >= effective_from),
    CONSTRAINT rent_terms_first_day_check CHECK (billing_method <> 'FIRST_OF_MONTH' OR cycle_day = 1),
    CONSTRAINT rent_terms_resident_start_unique UNIQUE (resident_id, effective_from),
    CONSTRAINT rent_terms_id_resident_hostel_unique UNIQUE (id, resident_id, hostel_id)
);
CREATE INDEX rent_terms_resident_effective_idx ON resident_rent_terms(resident_id, effective_from DESC);

CREATE TABLE bed_allocations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL,
    resident_id UUID NOT NULL,
    bed_id UUID NOT NULL,
    started_on DATE NOT NULL,
    ended_on DATE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT allocations_resident_hostel_fk FOREIGN KEY (resident_id, hostel_id) REFERENCES residents(id, hostel_id),
    CONSTRAINT allocations_bed_hostel_fk FOREIGN KEY (bed_id, hostel_id) REFERENCES beds(id, hostel_id),
    CONSTRAINT allocations_date_range_check CHECK (ended_on IS NULL OR ended_on >= started_on)
);
CREATE UNIQUE INDEX bed_allocations_one_active_bed_idx ON bed_allocations(bed_id) WHERE ended_on IS NULL;
CREATE UNIQUE INDEX bed_allocations_one_active_resident_idx ON bed_allocations(resident_id) WHERE ended_on IS NULL;
CREATE INDEX bed_allocations_resident_history_idx ON bed_allocations(resident_id, started_on DESC);

CREATE TABLE rent_records (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL,
    resident_id UUID NOT NULL,
    rent_terms_id UUID NOT NULL,
    period_start DATE NOT NULL,
    period_end DATE NOT NULL,
    due_date DATE NOT NULL,
    amount NUMERIC(12,2) NOT NULL CHECK (amount >= 0),
    record_type VARCHAR(24) NOT NULL CHECK (record_type IN ('PRORATION', 'CYCLE_RENT', 'ADJUSTMENT')),
    calculation_details JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT rent_records_resident_hostel_fk FOREIGN KEY (resident_id, hostel_id) REFERENCES residents(id, hostel_id),
    CONSTRAINT rent_records_terms_resident_hostel_fk FOREIGN KEY (rent_terms_id, resident_id, hostel_id) REFERENCES resident_rent_terms(id, resident_id, hostel_id),
    CONSTRAINT rent_records_period_check CHECK (period_end > period_start),
    CONSTRAINT rent_records_cycle_unique UNIQUE (resident_id, period_start, period_end, record_type),
    CONSTRAINT rent_records_id_hostel_unique UNIQUE (id, hostel_id),
    CONSTRAINT rent_records_id_resident_hostel_unique UNIQUE (id, resident_id, hostel_id)
);
CREATE INDEX rent_records_hostel_due_idx ON rent_records(hostel_id, due_date);
CREATE INDEX rent_records_resident_period_idx ON rent_records(resident_id, period_start DESC);

CREATE TABLE rent_payments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL,
    resident_id UUID NOT NULL,
    amount NUMERIC(12,2) NOT NULL CHECK (amount > 0),
    payment_date DATE NOT NULL,
    method VARCHAR(24) NOT NULL CHECK (method IN ('CASH', 'UPI', 'BANK_TRANSFER')),
    reference_number VARCHAR(120),
    note TEXT,
    recorded_by_owner_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT payments_resident_hostel_fk FOREIGN KEY (resident_id, hostel_id) REFERENCES residents(id, hostel_id),
    CONSTRAINT payments_owner_hostel_fk FOREIGN KEY (hostel_id, recorded_by_owner_id) REFERENCES hostels(id, owner_id),
    CONSTRAINT payments_id_resident_hostel_unique UNIQUE (id, resident_id, hostel_id)
);
CREATE INDEX rent_payments_resident_date_idx ON rent_payments(resident_id, payment_date DESC);

CREATE TABLE rent_payment_allocations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL,
    resident_id UUID NOT NULL,
    payment_id UUID NOT NULL,
    rent_record_id UUID NOT NULL,
    amount NUMERIC(12,2) NOT NULL CHECK (amount > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT allocations_payment_resident_hostel_fk FOREIGN KEY (payment_id, resident_id, hostel_id) REFERENCES rent_payments(id, resident_id, hostel_id),
    CONSTRAINT allocations_rent_record_resident_hostel_fk FOREIGN KEY (rent_record_id, resident_id, hostel_id) REFERENCES rent_records(id, resident_id, hostel_id),
    CONSTRAINT payment_allocations_idempotency_unique UNIQUE (payment_id, rent_record_id)
);
CREATE INDEX rent_payment_allocations_record_idx ON rent_payment_allocations(rent_record_id);

CREATE TABLE security_deposit_transactions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    hostel_id UUID NOT NULL,
    resident_id UUID NOT NULL,
    transaction_type VARCHAR(16) NOT NULL CHECK (transaction_type IN ('COLLECTION', 'DEDUCTION', 'REFUND')),
    amount NUMERIC(12,2) NOT NULL CHECK (amount > 0),
    transaction_date DATE NOT NULL,
    reason TEXT,
    recorded_by_owner_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT deposits_resident_hostel_fk FOREIGN KEY (resident_id, hostel_id) REFERENCES residents(id, hostel_id),
    CONSTRAINT deposits_owner_hostel_fk FOREIGN KEY (hostel_id, recorded_by_owner_id) REFERENCES hostels(id, owner_id)
);
CREATE INDEX deposit_transactions_resident_date_idx ON security_deposit_transactions(resident_id, transaction_date DESC);
