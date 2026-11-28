# Routes

Source: `inbound/http/*Routes.kt`, `Policies.kt`, `resources/`, `models/`. All through Traefik at
`http://api.localhost:8000`. JSON bodies unless noted.

Every route is an `Endpoint<In, Out>` defined once with `EndpointDefiner` (the id is the `Operations` id, e.g. `schedule.shifts.create`; a gate policy and
the service call) and mounted by the generic adapter in `platform/infrastructure/ktor/RestMount.kt`:
`rest` (no body), `restBody` (the input is `Request<Resource, Body>`) and `stream` (`Out` is a `Flow<SseEvent>`). The
adapter picks the library verb for the HTTP method and takes the `Access` (`customers` or `staffOnly`), the response
type and the OpenAPI `describe` block from the endpoint, so a route names none of them twice. The `operationId` is the
operation id in camel case (`schedule.shifts.create` is `scheduleShiftsCreate`). A bad path or query value (UUID, number,
date, instant) is 400 `invalid_request` before any service runs. Bodies are `@Serializable` DTOs
whose `init { require }` refuses a bad value (400 `invalid_request`). `GET /openapi.json` serves the contract built from
those `describe` blocks; every operation has a unique `operationId` (a Stove test checks the count).

## Auth column

| Value | Meaning |
|---|---|
| none | `Access.Public`, no token |
| customer | Policy `CustomerSignedIn`: token from the customer issuer. A staff token is 403 `forbidden_customer_only` |
| staff | Policy `ServiceAuthorizes`: the edge only needs a caller; the service asks the authorizer, so a token with no assignment on the branch is 403 `forbidden_<permission>`. `GET /staff/me` has no permission and keeps `StaffSignedIn` (`roles` has `staff` or `manager`, else 403 `no_staff_role`) |
| staff, branch | Staff at the edge; the service then asks the authorizer for the operation's permission on the booking's or path's branch (a `staff_assignment` row valid today), else 403 `forbidden_<permission>` |
| manager | The schedule operations need `schedule.read` or `schedule.write`, which the `manager` permission set holds: 403 `forbidden_schedule_read` or `forbidden_schedule_write` otherwise |

No token, an expired or unverifiable token, a wrong issuer or audience, or a token without `sub` is a bare 401.
A valid token of the wrong kind is 403 (it was 401 before the policies).

## Paging

Every collection route (`/types`, `/branches`, advisors, opening spans, shifts, calendar, `/staff/me`) answers
`{items, page, size, total}`. Query `page` (0-based, default 0) and `size` (default 10, at most 200); a bad value is 409
`invalid_page_size` or `invalid_page_number`. Paging is in memory, after the read. Free times stay
`{starts}`. The wire carries UTC instants only (no local dates, times or zones): free times, the calendar and the span, shift
reads take required `from` and `to` instants.

## Error shapes

Every error body is `{"code":"...","message":"..."}`, plus `nearby` on `slot_taken` (top-level array, the only extra).
`message` is generic text; clients read `code`. Service code throws only 409 (WARN log) or 500 (ERROR log); 400 comes
from parsing, 401 and 403 from the auth layer. There is no 404 and no 422 anywhere ([observability.md](observability.md)).

| Status | Code | When |
|---|---|---|
| 400 | `invalid_request` | A path or query value that does not parse (UUID, number, date, instant, enum), a malformed or incomplete JSON body, or a body whose `init { require }` refuses it (`from` not before `to`, `close` not after `open`, bad `kind`) |
| 401 | bare (no JSON) | Missing, malformed or unverifiable token, wrong issuer or audience, or no `sub` |
| 401 | `bad_token` | Customer token without `email` on a route that needs it (confirm) |
| 403 | `forbidden_customer_only`, `no_staff_role`, `forbidden_<permission>` | See auth column; a valid token of the wrong kind is 403 |
| 409 | `invalid_page_size`, `invalid_page_number` | Paging query out of range |
| 409 | `<what>_not_found` | `branch`, `booking`, `shift`, `advisor`. A booking not owned by the calling customer is also `booking_not_found` |
| 409 | `unknown_reference` | A write names an id that does not exist (foreign key violation, SQLSTATE 23503), e.g. an unknown skill |
| 409 | `slot_taken` | No advisor free at the time; body adds `nearby`, up to 5 free starts (UTC instants), omitted if none |
| 409 | `one_booking_per_day` | Customer has another live booking that local day, different from the request |
| 409 | `stale_version` | `version` in the body is not the booking's current version |
| 409 | `not_confirmed` | Booking is no longer `CONFIRMED` |
| 409 | `unknown_type`, `too_soon`, `too_far`, `outside_hours`, `not_on_grid`, `closed`, `not_past`, `bad_status` | The request breaks a booking rule (these were 422, and 400 for `bad_status`) |
| 500 | `database_unavailable` | No connection to a primary within 3 s (a failover): "We couldn't save that just now. Please try again." |
| 500 | `INTERNAL_ERROR` | Anything unexpected |

Check order for staff booking routes: booking lookup (409 `booking_not_found`), assignment (403 `forbidden_<permission>`), then the change. A staff caller learns which bookings exist on any branch; that is intended.
For branch routes the branch is read before the assignment check, so an unknown branch is 409 `branch_not_found` before 403. The request body is read before the service runs, so a malformed body is 400 before 403 on the staff body routes (hours, closure create, shift create, active, booking cancel and status).
Times are UTC instants in ISO-8601 (`2026-12-01T10:00:00Z`); `day` is a branch-local `YYYY-MM-DD`.

## Public and customer

| Method | Path | Auth | Request | Response | Errors |
|---|---|---|---|---|---|
| GET | `/healthz` | none | | 200 `ok` (text) | |
| GET | `/openapi.json` | none | | 200 OpenAPI 3.1 document | |
| GET | `/types` | customer | | 200 page of `{id,name,durationMinutes,skillId}` | 401 |
| GET | `/branches` | customer | query `skill` (required), `page`, `size` | 200 page of `{id,name}`, branches with an active advisor having the skill | 400 `invalid_request` (also a missing `skill`), 401 |
| GET | `/branches/{id}/free` | customer | query `type`, `from`, `to` (UTC instants, `from` before `to`, at most 31 days) | 200 `{starts:[UTC instant]}`, 30-minute grid inside the opening spans | 400 `invalid_request`, 409 `branch_not_found`/`unknown_reference` |
| POST | `/bookings` | customer | `{branchId, typeId, start}` | 201 booking view (also for a replay of the same request) | 409 `branch_not_found`/`slot_taken` (+`nearby`)/`one_booking_per_day`/`unknown_type`/`too_soon`/`too_far`/`outside_hours`/`not_on_grid`/`closed`, 400 `invalid_request`, 401 `bad_token` or bare, 403 |
| POST | `/bookings/{id}/cancel` | customer | `{version}` | 200 booking view, status `CANCELLED` | 409 `booking_not_found` (also another customer's)/`stale_version`/`not_confirmed`, 401, 403 |
| POST | `/bookings/{id}/reschedule` | customer | `{version, start}` | 200 booking view, version +1, same advisor if free | 409 `booking_not_found`/`stale_version`/`not_confirmed`/`slot_taken` (+`nearby`, up to 5)/`one_booking_per_day` and the booking rules as confirm (minus `unknown_type`), 400 |

Booking view: `{id, branchId, advisorId, typeId, start, end, status, version}`.

## Staff

| Method | Path | Auth | Request | Response | Errors |
|---|---|---|---|---|---|
| GET | `/staff/me` | staff | | 200 page of `{branchId, permissionSet}`, assignments valid today in each branch's local date, ordered by branch | 401, 403 `no_staff_role` |
| GET | `/staff/branches/{id}/calendar` | staff, branch | query `from`, `to` (UTC instants) | 200 page of booking view overlapping the window, all statuses, ordered by start | 400 `invalid_request`, 409 `branch_not_found`, 403 `forbidden_calendar_read` |
| GET | `/staff/branches/{id}/events` | staff, branch | | 200 `text/event-stream`, `Cache-Control: no-cache` | 409 `branch_not_found`, 403 `forbidden_calendar_read`, 401 |
| POST | `/staff/bookings/{id}/cancel` | staff, branch | `{version}` | 200 booking view `CANCELLED` | 409 `booking_not_found`/`stale_version`/`not_confirmed`, 403 `forbidden_booking_change` |
| POST | `/staff/bookings/{id}/status` | staff, branch | `{version, status}`, status `COMPLETED` or `NO_SHOW` | 200 booking view | 409 `bad_status`, `not_past` (end not yet passed), and as cancel; 403 `forbidden_booking_change` |

### SSE stream

Frames: `event:open` first, then `data:<json>` per event (no space after the colon); each NOTIFY payload is
`{"bookingId":n,"branchId":n,"event":"CONFIRMED|CANCELLED|RESCHEDULED|ADVISOR_CHANGED","version":n}`. After a LISTEN
reconnect every open stream receives `data:{"event":"RESYNC"}` (`BranchNotificationSource.kt`). Status changes (COMPLETED,
NO_SHOW) notify with the status as event. See [flows.md](flows.md).

## Manager (schedule writes)

All take the exclusive branch lock, then `reconcile` where noted ([flows.md](flows.md)). Auth: manager for the path
branch `{id}`. 409 `advisor_not_found` if the advisor is not in the branch; 403 `forbidden_schedule_write` without the manager permission set.

| Method | Path | Request | Response | Reconcile | Errors |
|---|---|---|---|---|---|
| PUT | `/staff/branches/{id}/opening-hours` | `[{from, to}]` dated UTC spans, not overlapping, `from < to` | 204; replaces every span inside the window from the earliest `from` to the latest `to`, spans partly outside keep their outside part | yes, within the window | 400 `invalid_request` (empty, overlapping or reversed spans) |
| POST | `/staff/branches/{id}/advisors/{advisor}/shifts` | `{from, to, kind?}` kind `SHIFT` (default) or `LEAVE` | 201 `{id}` | yes, that advisor | 400 `invalid_request` (bad kind), 409 `advisor_not_found` |
| DELETE | `/staff/branches/{id}/advisors/{advisor}/shifts/{shift}` | | 204 | yes, that advisor | 409 `shift_not_found` |
| PUT | `/staff/branches/{id}/advisors/{advisor}/skills/{skill}` | | 204, repeat is fine | no | 409 `advisor_not_found` |
| DELETE | `/staff/branches/{id}/advisors/{advisor}/skills/{skill}` | | 204 | yes, that advisor | 409 `advisor_not_found` |
| PUT | `/staff/branches/{id}/advisors/{advisor}/active` | `{active: bool}` | 204 | yes, that advisor | 409 `advisor_not_found` |

A skill id that does not exist returns 409 `unknown_reference`.

### Manager reads

Auth: manager for the path branch. `from` and `to` are required ISO instants (400 `invalid_request` otherwise). Writes use `forbidden_schedule_write`.

| Method | Path | Request | Response | Errors |
|---|---|---|---|---|
| GET | `/staff/branches/{id}/opening-hours` | query `from`, `to` | 200 page of `{from, to}`, opening spans overlapping the window | 403 `forbidden_schedule_read`, 409 `branch_not_found` |
| GET | `/staff/branches/{id}/advisors` | | 200 page of `{id, name, active, skills:[skill id]}`; `name` is the advisor's `staff_subject` | 403 `forbidden_schedule_read`, 409 `branch_not_found` |
| GET | `/staff/branches/{id}/advisors/{advisor}/shifts` | query `from`, `to` | 200 page of `{id, kind:"SHIFT"|"LEAVE", from, to}` overlapping the window | 403 `forbidden_schedule_read`, 409 `advisor_not_found` |
