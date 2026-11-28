-- Dev data: one bank, 50 branches, 3 advisors each, weekday shifts for the next 120 days.
INSERT INTO bank (name) VALUES ('Demo Bank');

INSERT INTO branch (bank_id, name, time_zone)
SELECT (SELECT id FROM bank), 'Branch ' || lpad(n::text, 2, '0'),
       CASE WHEN n % 5 = 0 THEN 'Europe/Berlin' ELSE 'Europe/London' END
FROM generate_series(1, 50) n;

INSERT INTO opening_hours (branch_id, period)
SELECT b.id,
       tstzrange((d + time '09:00') AT TIME ZONE b.time_zone, (d + time '17:00') AT TIME ZONE b.time_zone, '[)')
FROM branch b,
     generate_series(current_date::timestamp, (current_date + 119)::timestamp, interval '1 day') d
WHERE extract(isodow FROM d) <= 5;

INSERT INTO skill (name) VALUES ('Mortgage'), ('Savings'), ('Business');

INSERT INTO appointment_type (name, duration_minutes, skill_id)
SELECT s.name || ' ' || t.minutes || ' min', t.minutes, s.id
FROM skill s, (VALUES (30), (60)) t (minutes);

INSERT INTO advisor (branch_id, staff_subject)
SELECT b.id, 'staff-' || ltrim(substr(b.name, 8), '0') || '-' || n FROM branch b, generate_series(1, 3) n;

INSERT INTO advisor_skill (advisor_id, skill_id)
SELECT a.id, s.id FROM advisor a, skill s
WHERE (right(a.staff_subject, 1)::int + array_position(ARRAY['Mortgage', 'Savings', 'Business'], s.name)) % 3 <> 0;

INSERT INTO advisor_shift (advisor_id, period, kind)
SELECT a.id,
       tstzrange((d + time '09:00') AT TIME ZONE b.time_zone, (d + time '17:00') AT TIME ZONE b.time_zone, '[)'),
       'SHIFT'
FROM advisor a
JOIN branch b ON b.id = a.branch_id,
     generate_series(current_date::timestamp, (current_date + 119)::timestamp, interval '1 day') d
WHERE extract(isodow FROM d) <= 5;

INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set)
SELECT staff_subject, branch_id, current_date, current_date + 365,
       CASE WHEN staff_subject LIKE '%-1' THEN 'manager' ELSE 'staff' END
FROM advisor;
