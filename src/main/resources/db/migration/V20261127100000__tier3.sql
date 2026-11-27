-- Tier 3: waiting room for hot branches. Booking status gains HELD (a short hold for a waiting-room admit).
-- booking_no_overlap and booking_one_per_day already read "status <> 'CANCELLED'", so HELD rows count
-- against both with no change to either.

ALTER TABLE branch
    ADD COLUMN waiting_room_mode text NOT NULL DEFAULT 'OFF'
        CHECK (waiting_room_mode IN ('OFF', 'AUTO', 'ON'));

-- Scheduled windows in which a branch's waiting room is on.
CREATE TABLE waiting_room_window (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id bigint NOT NULL REFERENCES branch,
    period tstzrange NOT NULL
        CHECK (NOT isempty(period) AND NOT lower_inf(period) AND NOT upper_inf(period))
);
CREATE INDEX waiting_room_window_branch_period ON waiting_room_window USING gist (branch_id, period);

ALTER TABLE booking DROP CONSTRAINT booking_status_check;
ALTER TABLE booking
    ADD CONSTRAINT booking_status_check
        CHECK (status IN ('HELD', 'CONFIRMED', 'CANCELLED', 'COMPLETED', 'NO_SHOW')),
    ADD COLUMN hold_expires_at timestamptz,
    ADD CONSTRAINT booking_hold_expiry CHECK ((status = 'HELD') = (hold_expires_at IS NOT NULL));

CREATE INDEX booking_held_expiry ON booking (hold_expires_at) WHERE status = 'HELD';
