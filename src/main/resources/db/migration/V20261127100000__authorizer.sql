-- The authorizer catalogue: permissions, the operations that need them, and what each staff role holds.
-- staff_assignment stays the membership source (who holds which role where, and when).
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

CREATE TABLE authz_role_grant (
    role text NOT NULL CHECK (role IN ('staff', 'manager')),
    permission_id text NOT NULL REFERENCES authz_permission,
    PRIMARY KEY (role, permission_id)
);

CREATE TABLE authz_seed_ledger (
    migration_id text PRIMARY KEY,
    applied_at timestamptz NOT NULL DEFAULT now()
);
