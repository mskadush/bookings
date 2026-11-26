CREATE EXTENSION IF NOT EXISTS btree_gist SCHEMA public;

CREATE TABLE bank (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name text NOT NULL,
    booking_window_days int NOT NULL DEFAULT 30 CHECK (booking_window_days > 0),
    min_lead_minutes int NOT NULL DEFAULT 60 CHECK (min_lead_minutes >= 0)
);

CREATE TABLE branch (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    bank_id bigint NOT NULL REFERENCES bank,
    name text NOT NULL,
    time_zone text NOT NULL
);

CREATE TABLE opening_hours (
    branch_id bigint NOT NULL REFERENCES branch,
    day_of_week smallint NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
    open_time time NOT NULL,
    close_time time NOT NULL,
    PRIMARY KEY (branch_id, day_of_week),
    CHECK (close_time > open_time)
);

CREATE TABLE closure (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id bigint NOT NULL REFERENCES branch,
    period tstzrange NOT NULL
        CHECK (NOT isempty(period) AND NOT lower_inf(period) AND NOT upper_inf(period)),
    reason text NOT NULL DEFAULT ''
);
CREATE INDEX closure_branch ON closure USING gist (branch_id, period);

CREATE TABLE skill (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name text NOT NULL UNIQUE
);

CREATE TABLE advisor (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id bigint NOT NULL REFERENCES branch,
    staff_subject text NOT NULL UNIQUE,
    active boolean NOT NULL DEFAULT true
);

CREATE TABLE advisor_skill (
    advisor_id bigint NOT NULL REFERENCES advisor,
    skill_id bigint NOT NULL REFERENCES skill,
    PRIMARY KEY (advisor_id, skill_id)
);

CREATE TABLE advisor_shift (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    advisor_id bigint NOT NULL REFERENCES advisor,
    period tstzrange NOT NULL
        CHECK (NOT isempty(period) AND NOT lower_inf(period) AND NOT upper_inf(period)),
    kind text NOT NULL CHECK (kind IN ('SHIFT', 'LEAVE'))
);
CREATE INDEX advisor_shift_advisor ON advisor_shift USING gist (advisor_id, period);

CREATE TABLE appointment_type (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name text NOT NULL,
    duration_minutes int NOT NULL CHECK (duration_minutes IN (30, 60)),
    skill_id bigint NOT NULL REFERENCES skill
);

CREATE TABLE customer (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    external_subject text NOT NULL UNIQUE,
    email text NOT NULL
);

CREATE TABLE staff_assignment (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    staff_subject text NOT NULL,
    branch_id bigint NOT NULL REFERENCES branch,
    valid_from date NOT NULL,
    valid_to date NOT NULL,
    role text NOT NULL CHECK (role IN ('staff', 'manager')),
    CHECK (valid_to >= valid_from)
);
CREATE INDEX staff_assignment_subject ON staff_assignment (staff_subject);

CREATE TABLE booking (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id bigint NOT NULL REFERENCES customer,
    advisor_id bigint NOT NULL REFERENCES advisor,
    branch_id bigint NOT NULL REFERENCES branch,
    type_id bigint NOT NULL REFERENCES appointment_type,
    period tstzrange NOT NULL
        CHECK (NOT isempty(period) AND NOT lower_inf(period) AND NOT upper_inf(period)),
    local_date date NOT NULL,
    status text NOT NULL DEFAULT 'CONFIRMED'
        CHECK (status IN ('CONFIRMED', 'CANCELLED', 'COMPLETED', 'NO_SHOW')),
    version int NOT NULL DEFAULT 1,
    CONSTRAINT booking_no_overlap
        EXCLUDE USING gist (advisor_id WITH =, period WITH &&) WHERE (status <> 'CANCELLED')
);
CREATE UNIQUE INDEX booking_one_per_day ON booking (customer_id, local_date) WHERE status <> 'CANCELLED';
CREATE INDEX booking_branch_period ON booking USING gist (branch_id, period);

CREATE TABLE outbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    booking_id bigint NOT NULL REFERENCES booking,
    event text NOT NULL CHECK (event IN ('CONFIRMED', 'RESCHEDULED', 'ADVISOR_CHANGED', 'CANCELLED')),
    version int NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    sent_at timestamptz,
    UNIQUE (booking_id, event, version)
);
CREATE INDEX outbox_unsent ON outbox (id) WHERE sent_at IS NULL;

CREATE TABLE audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    booking_id bigint NOT NULL REFERENCES booking,
    who text NOT NULL,
    what text NOT NULL,
    at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX audit_booking ON audit (booking_id);
