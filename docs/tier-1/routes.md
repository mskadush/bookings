# Routes

Source: `App.kt:47`, `Availability.kt:109`, `Confirm.kt:142`, `ChangeRoutes.kt:35`, `ScheduleRoutes.kt`,
`StaffAccess.kt:52`. All through Traefik at `http://api.localhost:8000`. JSON bodies unless noted.

## Auth column

| Value | Meaning |
|---|---|
| none | No token |
| customer | Bearer JWT from the customer issuer; needs `sub` and `email` claims, else 401 `bad_token` (`Auth.kt:45`) |
| staff | Bearer JWT from the staff issuer with `roles` containing `staff` or `manager`, else 403 `no_staff_role` |
| staff, branch | As staff, plus a `staff_assignment` row valid today for the booking's or path's branch, else 403 `not_assigned` |
| manager | As staff, branch, and the assignment role is `manager`, else 403 `manager_only` |

## Error shapes

| Status | Body | When |
|---|---|---|
| 400 | `{"error":"bad_request"}` | Bad number, date, instant or enum, and a malformed or incomplete JSON body (`App.kt`) |
| 400 | `{"error":"unknown_reference"}` | A write names an id that does not exist (foreign key violation, SQLSTATE 23503), e.g. an unknown skill |
| 400 | `{"error":"bad_<name>"}` | Path or query number missing or not numeric (`App.kt:31`); `bad_status` for a status other than COMPLETED/NO_SHOW |
| 401 | Ktor default (no JSON) | Missing, malformed or unverifiable token, wrong issuer, or wrong audience |
| 401 | `{"error":"bad_token"}` | Token verified but `sub`/`email` (customer) or `sub` (staff) missing |
| 403 | `{"error":"no_staff_role"}`, `not_assigned`, `manager_only` | See auth column |
| 404 | `{"error":"<what>_not_found"}` | `branch`, `booking`, `closure`, `shift`, `advisor`. For a booking not owned by the calling customer: `booking_not_found` |
| 409 | `{"error":"slot_taken","nearby":["<UTC instant>", ...]}` | No advisor free at the time; `nearby` has up to 5 free starts, omitted if none |
| 409 | `{"error":"one_booking_per_day"}` | Customer has another live booking that local day, different from the request |
| 409 | `{"error":"stale_version"}` | `version` in the body is not the booking's current version |
| 409 | `{"error":"not_confirmed"}` | Booking is no longer `CONFIRMED` |
| 422 | `{"error":"<reason>"}` | `unknown_type`, `too_soon`, `too_far`, `outside_hours`, `not_on_grid`, `closed`, `not_past` |

Check order for staff booking routes: booking lookup (404), role claim (403), assignment (403), body, then the change.
For branch routes the branch is read before the assignment check, so an unknown branch is 404 before 403.
Times are UTC instants in ISO-8601 (`2026-12-01T10:00:00Z`); `day` is a branch-local `YYYY-MM-DD`.

## Public and customer

| Method | Path | Auth | Request | Response | Errors |
|---|---|---|---|---|---|
| GET | `/healthz` | none | | 200 `ok` (text) | |
| GET | `/types` | customer | | 200 `[{id,name,durationMinutes,skillId}]` | 401 |
| GET | `/branches` | customer | query `skill` (required), `page` (0-based, 10 per page) | 200 `[{id,name}]` branches with an active advisor having the skill | 400 `bad_skill`, 401 |
| GET | `/branches/{id}/free` | customer | query `type`, `day` | 200 `{timeZone, starts:[UTC instant]}`, 30-minute grid | 400 `bad_type`/`bad_id`/`bad_request`, 404 `branch_not_found`, 422 `unknown_type`, 401 |
| POST | `/bookings` | customer | `{branchId, typeId, start}` | 201 booking view (also for a replay of the same request) | 404 `branch_not_found`, 409 `slot_taken` (+`nearby`) / `one_booking_per_day`, 422 `unknown_type`/`too_soon`/`too_far`/`outside_hours`/`not_on_grid`/`closed`, 400, 401 |
| POST | `/bookings/{id}/cancel` | customer | `{version}` | 200 booking view, status `CANCELLED` | 404 `booking_not_found` (also another customer's), 409 `stale_version`/`not_confirmed`, 401 |
| POST | `/bookings/{id}/reschedule` | customer | `{version, start}` | 200 booking view, version +1, same advisor if free | 404, 409 `stale_version`/`not_confirmed`/`slot_taken` (+`nearby`, up to 5)/`one_booking_per_day`, 422 as confirm (minus `unknown_type`), 400 |

Booking view: `{id, branchId, advisorId, typeId, start, end, localDate, status, version}`.

## Staff

| Method | Path | Auth | Request | Response | Errors |
|---|---|---|---|---|---|
| GET | `/staff/me` | staff | | 200 `[{branchId, role}]`, assignments valid today in each branch's local date, ordered by branch | 401, 403 `no_staff_role` |
| GET | `/staff/branches/{id}/calendar` | staff, branch | query `day` optional (default: today in branch zone) | 200 `[booking view]` for that local day, all statuses, ordered by start | 404 `branch_not_found`, 403, 400 |
| GET | `/staff/branches/{id}/events` | staff, branch | | 200 `text/event-stream`, `Cache-Control: no-cache` | 404, 403, 401 |
| POST | `/staff/bookings/{id}/cancel` | staff, branch | `{version}` | 200 booking view `CANCELLED` | 404 `booking_not_found`, 403, 409 `stale_version`/`not_confirmed` |
| POST | `/staff/bookings/{id}/status` | staff, branch | `{version, status}`, status `COMPLETED` or `NO_SHOW` | 200 booking view | 400 `bad_status`, 422 `not_past` (end not yet passed), 404, 403, 409 as cancel |

### SSE stream

Frames: `: open` comment first, then `data: <json>` per event; each NOTIFY payload is
`{"bookingId":n,"branchId":n,"event":"CONFIRMED|CANCELLED|RESCHEDULED|ADVISOR_CHANGED","version":n}`. After a LISTEN
reconnect every open stream receives `data: {"event":"RESYNC"}` (`BranchEvents.kt:18`). Status changes (COMPLETED,
NO_SHOW) notify with the status as event. See [flows.md](flows.md).

## Manager (schedule writes)

All take the exclusive branch lock, then `reconcile` where noted ([flows.md](flows.md)). Auth: manager for the path
branch `{id}`. 404 `advisor_not_found` if the advisor is not in the branch.

| Method | Path | Request | Response | Reconcile | Errors |
|---|---|---|---|---|---|
| PUT | `/staff/branches/{id}/opening-hours/{dow}` | `{open:"HH:mm", close:"HH:mm"}`, `dow` 1..7 | 204 | no | 400 (close not after open, bad dow) |
| POST | `/staff/branches/{id}/closures` | `{from, to, reason?}` UTC instants | 201 `{id}` | yes, within the closure span | 400 (`from` not before `to`) |
| DELETE | `/staff/branches/{id}/closures/{closure}` | | 204 | no | 404 `closure_not_found` |
| POST | `/staff/branches/{id}/advisors/{advisor}/shifts` | `{from, to, kind?}` kind `SHIFT` (default) or `LEAVE` | 201 `{id}` | yes, that advisor | 400 (bad kind), 404 `advisor_not_found` |
| DELETE | `/staff/branches/{id}/advisors/{advisor}/shifts/{shift}` | | 204 | yes, that advisor | 404 `shift_not_found` |
| PUT | `/staff/branches/{id}/advisors/{advisor}/skills/{skill}` | | 204, repeat is fine | no | 404 |
| DELETE | `/staff/branches/{id}/advisors/{advisor}/skills/{skill}` | | 204 | yes, that advisor | 404 |
| PUT | `/staff/branches/{id}/advisors/{advisor}/active` | `{active: bool}` | 204 | yes, that advisor | 404 |

A skill id that does not exist returns 400 `unknown_reference`.

### Manager reads

Auth: manager for the path branch. `from` and `to` are required ISO instants (400 `bad_request` otherwise).

| Method | Path | Request | Response | Errors |
|---|---|---|---|---|
| GET | `/staff/branches/{id}/closures` | query `from`, `to` | 200 `[{id, from, to, reason}]` closures overlapping the window | 403 `manager_only`, 404 |
| GET | `/staff/branches/{id}/advisors` | | 200 `[{id, name, active, skills:[skill id]}]`; `name` is the advisor's `staff_subject` | 403 `manager_only`, 404 |
| GET | `/staff/branches/{id}/advisors/{advisor}/shifts` | query `from`, `to` | 200 `[{id, kind:"SHIFT"|"LEAVE", from, to}]` overlapping the window | 403 `manager_only`, 404 `advisor_not_found` |
