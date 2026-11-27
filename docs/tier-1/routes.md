# Routes

Source: `inbound/http/*Routes.kt`, `Policies.kt`, `resources/`, `models/`. All through Traefik at
`http://api.localhost:8000`. JSON bodies unless noted.

Every route is a library verb (`get`, `post`, `put`, `delete`, `sse` from `za.skadush.framework.http`) on a typed
`@Resource` class, with an `Access` (`Policy` or `Public`), an action id (`resource:verb`) and a `describe` block with a
unique `operationId`. A bad path or query value (UUID, number, date, instant, `dow` outside 1..7) is 400
`invalid_request` before any service runs. Bodies are `@Serializable` DTOs whose `init { require }` refuses a bad value
(400 `invalid_request`). `GET /openapi.json` serves the contract built from those `describe` blocks; every operation has
a unique `operationId`.

## Auth column

| Value | Meaning |
|---|---|
| none | `Access.Public`, no token |
| customer | Policy `CustomerSignedIn`: token from the customer issuer. A staff token is 403 `forbidden_customer_only` |
| staff | Policy `StaffSignedIn`: token from the staff issuer with `roles` containing `staff` or `manager`, else 403 `no_staff_role`. A customer token is 403 |
| staff, branch | Staff, plus `CanViewBranch` or `CanChangeBooking`: a `staff_assignment` row valid today for the booking's or path's branch, else 403 `forbidden_<permission>` |
| manager | Staff, plus `CanManageSchedule`: the assignment role is `manager`, else 403 `forbidden_schedule_read` or `forbidden_schedule_write` |

No token, an expired or unverifiable token, a wrong issuer or audience, or a token without `sub` is a bare 401.
A valid token of the wrong kind is 403 (it was 401 before the policies).

## Paging

Every collection route (`/types`, `/branches`, advisors, closures, shifts, calendar, `/staff/me`) answers
`{items, page, size, total}`. Query `page` (0-based, default 0) and `size` (default 10, at most 200); a bad value is 409
`invalid_page_size` or `invalid_page_number`. Paging is in memory, after the read. Free times stay
`{timeZone, starts}`; the closure, shift and calendar window reads keep their required `from`/`to` or optional `day`.

## Error shapes

| Status | Body | When |
|---|---|---|
Every body is `{"code":"...","message":"..."}` (plus `nearby` on `slot_taken`). `message` is generic text; clients read `code`.
Service code throws only 409 (WARN log) or 500 (ERROR log); 401 and 403 come from auth, 400 from parsing.

| Status | Code | When |
|---|---|---|
| 400 | `invalid_request` | Bad number, date, instant or enum, and a malformed or incomplete JSON body |
| 400 | `invalid_request` | Also a path or query value that does not parse (UUID, number, date) |
| 401 | bare (no JSON) | Missing, malformed or unverifiable token, wrong issuer or audience, or no `sub` |
| 401 | `bad_token` | Customer token without `email` on a route that needs it (confirm) |
| 409 | `invalid_page_size`, `invalid_page_number` | Paging query out of range |
| 403 | `forbidden_customer_only`, `no_staff_role`, `forbidden_<permission>` | See auth column |
| 409 | `<what>_not_found` | `branch`, `booking`, `closure`, `shift`, `advisor`. For a booking not owned by the calling customer: `booking_not_found` |
| 409 | `unknown_reference` | A write names an id that does not exist (foreign key violation, SQLSTATE 23503), e.g. an unknown skill |
| 409 | `slot_taken` | No advisor free at the time; body adds `nearby`, up to 5 free starts (UTC instants), omitted if none |
| 409 | `one_booking_per_day` | Customer has another live booking that local day, different from the request |
| 409 | `stale_version` | `version` in the body is not the booking's current version |
| 409 | `not_confirmed` | Booking is no longer `CONFIRMED` |
| 409 | `unknown_type`, `too_soon`, `too_far`, `outside_hours`, `not_on_grid`, `closed`, `not_past`, `bad_status` | The request breaks a booking rule (formerly 422, and 400 for `bad_status`) |
| 500 | `INTERNAL_ERROR` | Anything unexpected |

Check order for staff booking routes: booking lookup (409 `booking_not_found`), role claim (403), assignment (403), body, then the change.
For branch routes the branch is read before the assignment check, so an unknown branch is 409 `branch_not_found` before 403.
Times are UTC instants in ISO-8601 (`2026-12-01T10:00:00Z`); `day` is a branch-local `YYYY-MM-DD`.

## Public and customer

| Method | Path | Auth | Request | Response | Errors |
|---|---|---|---|---|---|
| GET | `/healthz` | none | | 200 `ok` (text) | |
| GET | `/openapi.json` | none | | 200 OpenAPI 3.1 document | |
| GET | `/types` | customer | | 200 page of `{id,name,durationMinutes,skillId}` | 401 |
| GET | `/branches` | customer | query `skill` (required), `page`, `size` | 200 page of `{id,name}`, branches with an active advisor having the skill | 400 `bad_skill`, 401 |
| GET | `/branches/{id}/free` | customer | query `type`, `day` | 200 `{timeZone, starts:[UTC instant]}`, 30-minute grid | 400 `bad_type`/`bad_id`/`bad_request`, 404 `branch_not_found`, 422 `unknown_type`, 401 |
| POST | `/bookings` | customer | `{branchId, typeId, start}` | 201 booking view (also for a replay of the same request) | 404 `branch_not_found`, 409 `slot_taken` (+`nearby`) / `one_booking_per_day`, 422 `unknown_type`/`too_soon`/`too_far`/`outside_hours`/`not_on_grid`/`closed`, 400, 401 |
| POST | `/bookings/{id}/cancel` | customer | `{version}` | 200 booking view, status `CANCELLED` | 404 `booking_not_found` (also another customer's), 409 `stale_version`/`not_confirmed`, 401 |
| POST | `/bookings/{id}/reschedule` | customer | `{version, start}` | 200 booking view, version +1, same advisor if free | 404, 409 `stale_version`/`not_confirmed`/`slot_taken` (+`nearby`, up to 5)/`one_booking_per_day`, 422 as confirm (minus `unknown_type`), 400 |

Booking view: `{id, branchId, advisorId, typeId, start, end, localDate, status, version}`.

## Staff

| Method | Path | Auth | Request | Response | Errors |
|---|---|---|---|---|---|
| GET | `/staff/me` | staff | | 200 page of `{branchId, role}`, assignments valid today in each branch's local date, ordered by branch | 401, 403 `no_staff_role` |
| GET | `/staff/branches/{id}/calendar` | staff, branch | query `day` optional (default: today in branch zone) | 200 page of booking view for that local day, all statuses, ordered by start | 404 `branch_not_found`, 403, 400 |
| GET | `/staff/branches/{id}/events` | staff, branch | | 200 `text/event-stream`, `Cache-Control: no-cache` | 404, 403, 401 |
| POST | `/staff/bookings/{id}/cancel` | staff, branch | `{version}` | 200 booking view `CANCELLED` | 404 `booking_not_found`, 403, 409 `stale_version`/`not_confirmed` |
| POST | `/staff/bookings/{id}/status` | staff, branch | `{version, status}`, status `COMPLETED` or `NO_SHOW` | 200 booking view | 400 `bad_status`, 422 `not_past` (end not yet passed), 404, 403, 409 as cancel |

### SSE stream

Frames: `event:open` first, then `data:<json>` per event (no space after the colon); each NOTIFY payload is
`{"bookingId":n,"branchId":n,"event":"CONFIRMED|CANCELLED|RESCHEDULED|ADVISOR_CHANGED","version":n}`. After a LISTEN
reconnect every open stream receives `data:{"event":"RESYNC"}` (`BranchEvents.kt:18`). Status changes (COMPLETED,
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

A skill id that does not exist returns 409 `unknown_reference`.

### Manager reads

Auth: manager for the path branch. `from` and `to` are required ISO instants (400 `invalid_request` otherwise).

| Method | Path | Request | Response | Errors |
|---|---|---|---|---|
| GET | `/staff/branches/{id}/closures` | query `from`, `to` | 200 page of `{id, from, to, reason}`, closures overlapping the window | 403 `forbidden_schedule_read`, 404 |
| GET | `/staff/branches/{id}/advisors` | | 200 page of `{id, name, active, skills:[skill id]}`; `name` is the advisor's `staff_subject` | 403 `forbidden_schedule_read`, 404 |
| GET | `/staff/branches/{id}/advisors/{advisor}/shifts` | query `from`, `to` | 200 page of `{id, kind:"SHIFT"|"LEAVE", from, to}` overlapping the window | 403 `forbidden_schedule_read`, 404 `advisor_not_found` |
