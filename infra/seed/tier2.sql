-- Tier 2 dev data: branches 51..800 on top of the Tier 1 seed (same shape: 3 advisors, weekday shifts for 120 days).
-- The ORDER BY keeps a branch's 3 advisor ids consecutive, so the (id + skill) % 3 rule gives every skill an advisor.
-- Run once with scripts/seed-t2.sh. Inserts nothing when the branches exist.
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO branch (bank_id, name, time_zone)
SELECT (SELECT max(id) FROM bank), 'Branch ' || lpad(n::text, 2, '0'),
       CASE WHEN n % 5 = 0 THEN 'Europe/Berlin' ELSE 'Europe/London' END
FROM generate_series(51, 800) n
WHERE (SELECT count(*) FROM branch) < 800;

CREATE TEMP TABLE fresh ON COMMIT DROP AS
SELECT id, time_zone FROM branch b WHERE NOT EXISTS (SELECT 1 FROM opening_hours o WHERE o.branch_id = b.id);

INSERT INTO opening_hours (branch_id, day_of_week, open_time, close_time)
SELECT f.id, d, time '09:00', time '17:00' FROM fresh f, generate_series(1, 5) d;

INSERT INTO advisor (branch_id, staff_subject)
SELECT f.id, 'staff-' || f.id || '-' || n FROM fresh f, generate_series(1, 3) n ORDER BY f.id, n;

INSERT INTO advisor_skill (advisor_id, skill_id)
SELECT a.id, s.id FROM advisor a JOIN fresh f ON f.id = a.branch_id, skill s WHERE (a.id + s.id) % 3 <> 0;

INSERT INTO advisor_shift (advisor_id, period, kind)
SELECT a.id,
       tstzrange((d + time '09:00') AT TIME ZONE f.time_zone, (d + time '17:00') AT TIME ZONE f.time_zone, '[)'),
       'SHIFT'
FROM advisor a JOIN fresh f ON f.id = a.branch_id,
     generate_series(current_date::timestamp, (current_date + 119)::timestamp, interval '1 day') d
WHERE extract(isodow FROM d) <= 5;

INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, role)
SELECT a.staff_subject, a.branch_id, current_date, current_date + 365,
       CASE WHEN a.staff_subject LIKE '%-1' THEN 'manager' ELSE 'staff' END
FROM advisor a JOIN fresh f ON f.id = a.branch_id;
COMMIT;
