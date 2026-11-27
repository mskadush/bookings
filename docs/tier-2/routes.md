# Routes

Routes, auth and error shapes are as in [Tier 1](../tier-1/routes.md). Only one route behaves differently.

| Method | Path | Tier 2 behaviour |
|---|---|---|
| GET | `/branches/{id}/free` | Same request and response. The type is looked up in the database (422 `unknown_type` as before); the day's inputs come from `FreeTimesCache`, loaded on a miss (404 `branch_not_found` is raised by that load, so a known branch is answered from the cache). Answers can be up to one minute behind a change this process has not seen, and a booking the cache missed ends as 409 on confirm |

Staff schedule writes (`PUT/POST/DELETE /staff/branches/{id}/...`, the manager routes) and the SSE stream
(`/staff/branches/{id}/events`) are unchanged, except that a rule write now also emits one event `{"event":"SCHEDULE","branchId":N}`
on the stream; the staff app refetches on every event, so it needs no change.
