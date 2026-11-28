CREATE EXTENSION IF NOT EXISTS btree_gist SCHEMA public;

CREATE TABLE bank (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    name text NOT NULL,
    booking_window_days int NOT NULL DEFAULT 30 CHECK (booking_window_days > 0),
    min_lead_minutes int NOT NULL DEFAULT 60 CHECK (min_lead_minutes >= 0)
);

CREATE TABLE branch (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    bank_id uuid NOT NULL REFERENCES bank,
    name text NOT NULL,
    time_zone text NOT NULL
);

CREATE TABLE opening_hours (
    branch_id uuid NOT NULL REFERENCES branch,
    day_of_week smallint NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
    open_time time NOT NULL,
    close_time time NOT NULL,
    PRIMARY KEY (branch_id, day_of_week),
    CHECK (close_time > open_time) -- MS - Can we get custom messages returned from the database on conflict?
);

CREATE TABLE closure (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    branch_id uuid NOT NULL REFERENCES branch,
    period tstzrange NOT NULL
        CHECK (NOT isempty(period) AND NOT lower_inf(period) AND NOT upper_inf(period)),
    reason text NOT NULL DEFAULT ''
);
CREATE INDEX closure_branch ON closure USING gist (branch_id, period);

CREATE TABLE skill (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    name text NOT NULL UNIQUE
);

CREATE TABLE advisor (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    branch_id uuid NOT NULL REFERENCES branch,
    staff_subject text NOT NULL UNIQUE,
    active boolean NOT NULL DEFAULT true
);

CREATE TABLE advisor_skill (
    advisor_id uuid NOT NULL REFERENCES advisor,
    skill_id uuid NOT NULL REFERENCES skill,
    PRIMARY KEY (advisor_id, skill_id)
);

CREATE TABLE advisor_shift (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    advisor_id uuid NOT NULL REFERENCES advisor,
    period tstzrange NOT NULL
        CHECK (NOT isempty(period) AND NOT lower_inf(period) AND NOT upper_inf(period)),
    kind text NOT NULL CHECK (kind IN ('SHIFT', 'LEAVE'))
);
CREATE INDEX advisor_shift_advisor ON advisor_shift USING gist (advisor_id, period);

CREATE TABLE appointment_type (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    name text NOT NULL,
    duration_minutes int NOT NULL CHECK (duration_minutes IN (30, 60)),
    skill_id uuid NOT NULL REFERENCES skill
);

CREATE TABLE customer (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    external_subject text NOT NULL UNIQUE,
    email text NOT NULL
);

CREATE TABLE staff_assignment (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    staff_subject text NOT NULL,
    branch_id uuid NOT NULL REFERENCES branch,
    valid_from date NOT NULL,
    valid_to date NOT NULL,
    permission_set text NOT NULL CHECK (permission_set IN ('staff', 'manager')),
    CHECK (valid_to >= valid_from)
);
CREATE INDEX staff_assignment_subject ON staff_assignment (staff_subject);

CREATE TABLE booking (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    customer_id uuid NOT NULL REFERENCES customer,
    advisor_id uuid NOT NULL REFERENCES advisor,
    branch_id uuid NOT NULL REFERENCES branch,
    type_id uuid NOT NULL REFERENCES appointment_type,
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
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    booking_id uuid NOT NULL REFERENCES booking,
    event text NOT NULL CHECK (event IN ('CONFIRMED', 'RESCHEDULED', 'ADVISOR_CHANGED', 'CANCELLED')),
    version int NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    sent_at timestamptz,
    attempts int NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (booking_id, event, version)
);
CREATE INDEX outbox_unsent ON outbox (id) WHERE sent_at IS NULL;

CREATE TABLE audit (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    booking_id uuid NOT NULL REFERENCES booking,
    who text NOT NULL,
    what text NOT NULL,
    at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX audit_booking ON audit (booking_id);

-- The authorizer catalogue: permissions, the operations that need them, and what each permission set holds.
-- staff_assignment stays the membership source (who holds which permission set where, and when).
-- Rows are written by append-only seed blocks recorded in authz_seed_ledger, never by this migration.
CREATE TABLE authz_permission (
    id text PRIMARY KEY,
    error_code text NOT NULL,
    description text NOT NULL
);

CREATE TABLE authz_operation (
    id text PRIMARY KEY,
    permission_id text REFERENCES authz_permission,
    description text NOT NULL
);

CREATE TABLE authz_permission_set_grant (
    permission_set text NOT NULL CHECK (permission_set IN ('staff', 'manager')),
    permission_id text NOT NULL REFERENCES authz_permission,
    PRIMARY KEY (permission_set, permission_id)
);

CREATE TABLE authz_seed_ledger (
    migration_id text PRIMARY KEY,
    applied_at timestamptz NOT NULL DEFAULT now()
);
