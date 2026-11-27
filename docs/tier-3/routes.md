# Routes

Differences from [Tier 1](../tier-1/routes.md). Everything else is unchanged.

| Method, path | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /branches/{id}/waiting-room` | customer | `{typeId, day}` | 200 `RoomStatus` (`QUEUED`, place) | 409 `waiting_room_off` (room is off: book directly) |
| `GET /branches/{id}/waiting-room` | customer | none | 200 `{active, state, position?, hold?}`; `state` is `NOT_QUEUED`, `QUEUED` or `ADMITTED` (with `hold {bookingId, version, expiresAt}`) | none |
| `POST /holds/{id}/confirm` | customer | `{version}` | 200 booking view, status `CONFIRMED`, mail queued | 404 `booking_not_found` (not yours), 409 `stale_version`, `not_held`, `hold_expired`, `hold_lost` |
| `POST /bookings` (changed) | customer | as Tier 1 | as Tier 1 | **429 `waiting_room`** while the branch's room is on |

Every customer and staff route additionally answers 401 for a token whose tenant is not homed in this region
([auth.md](auth.md)). `GET /branches/{id}/free` also counts a picker view for the waiting room.

`GET /staff/branches/{id}/events` is unchanged on the wire; its source is Redis ([flows.md](flows.md)).
