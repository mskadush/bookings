# Auth

Two JWT providers are installed in `Jwt.kt` (`installAuth`): `customer` and `staff`. Routes sit in `signedIn { }`, an
`authenticate("customer", "staff", strategy = Optional)` block with a route plugin that turns the verified principal into
the library's `Caller` (subject, roles, kind). A missing or invalid token passes through as no caller and the edge
answers a bare 401. The decision after that is the policy of each route, never the provider: customer routes keep `CustomerSignedIn`, staff routes use `ServiceAuthorizes` and the service decides, once.

| Policy | Passes when | Denial |
|---|---|---|
| `CustomerSignedIn` | caller kind is customer | 403 `forbidden_customer_only` |
| `StaffSignedIn` | kind staff and `roles` has `staff` or `manager` | 403 `no_staff_role` |

A customer token on a staff route, or a staff token on a customer route, is 403 (a token of the wrong kind verifies, so
it is refused by the policy). The branch check is not a route policy: every public service function opens with
`access.ensure(ctx, Operations.X, branchId)` (`StaffAccessService.ensure`; an operation with no permission passes), which reads the caller's assignments valid
today on that branch and asks the authorizer for the operation's permission, else 403 `forbidden_<permission>`.

| | Customer | Staff |
|---|---|---|
| Provider name | `customer` | `staff` |
| Issuer (env) | `CUSTOMER_ISSUER` = `http://idp.localhost:8000/customer` | `STAFF_ISSUER` = `http://idp.localhost:8000/staff` |
| JWKS (env) | `CUSTOMER_JWKS_URL` = `http://mock-idp:8080/customer/jwks` | `STAFF_JWKS_URL` = `http://mock-idp:8080/staff/jwks` |
| Audience | Verified against `TOKEN_AUDIENCE` (default `booking`, `Jwt.kt`); a token for another audience gets 401. Mock IdP sets `aud: ["booking"]` | Same |
| Claims used | `sub` (becomes `customer.external_subject`), `email` | `sub`, `roles` (list; needs `staff` or `manager`) |
| Missing claim | no `sub`: bare 401; no `email` on confirm: 401 `bad_token` | no `sub`: bare 401; no role: 403 `no_staff_role` |

Issuer and JWKS hosts differ on purpose: browsers reach the IdP as `idp.localhost:8000`, so tokens carry that issuer, while
the API fetches keys over the compose network (`compose.yaml:133`, `.env`). JWKS are fetched by the `auth0` `JwkProvider`
defaults; the code sets no cache or rate-limit options.

## Staff assignment (`StaffAccessService.kt:36`, `StaffAccessRepository.kt`)

The IdP's `roles` claim (read only in `Jwt.kt`, mapped to permission sets) is a coarse gate. The branch decision comes from `staff_assignment`:

```sql
SELECT permission_set FROM staff_assignment
WHERE staff_subject = ? AND branch_id = ? AND valid_from <= ? AND valid_to >= ?
ORDER BY (permission_set = 'manager') DESC LIMIT 1
```

- Callers pass a branch loaded from the booking (booking routes) or the path (branch routes), never a client body field.
- The permission set's permissions come from the authorizer catalogue (`authz_*` tables, seeded once through `authz_seed_ledger`).
  A route needs the permission of its operation on the branch, else 403 `forbidden_<permission>`
  (`forbidden_booking_change`, `forbidden_calendar_read`, `forbidden_schedule_read`, `forbidden_schedule_write`).
  Schedule routes need `manager`; `staff` holds `booking.change` and `calendar.read`. Boot fails if a declared
  operation has no catalogue row.
- "Today" is each branch's local date, both in `staffFor` and in `GET /staff/me` (per assignment). The staff app takes its
  branch list from `/staff/me`, not from the token.
- Seed: every advisor `staff-<branch>-<n>` is assigned to its branch from the migration day for 365 days, `n = 1` as
  `manager`, others as `staff` (`V20261126100100__seed.sql`).

## Login and token use

```mermaid
sequenceDiagram
  participant B as "Browser (Vue app)"
  participant I as "Mock IdP (idp.localhost:8000)"
  participant A as "API"
  participant J as "IdP JWKS (mock-idp:8080)"
  B->>B: "random verifier, state, challenge = SHA-256(verifier), store in sessionStorage"
  B->>I: "GET /customer|staff/authorize?response_type=code&code_challenge_method=S256&client_id=..."
  I-->>B: "302 to app origin with code, state"
  B->>I: "POST /<issuer>/token grant_type=authorization_code, code, code_verifier"
  I-->>B: "access_token (JWT, 1 h)"
  B->>B: "sessionStorage token"
  B->>A: "GET/POST with Authorization: Bearer"
  A->>J: "GET /<issuer>/jwks (key set)"
  A->>A: "verify signature and issuer, read sub, email or roles"
  opt "staff route with a branch"
    A->>A: "SELECT staff_assignment valid today"
  end
  A-->>B: "200, or 401, 403"
```

## PKCE login in the web apps

`web/customer/src/auth.ts` and `web/staff/src/auth.ts` are identical except for the issuer path (`/customer`, `/staff`):
hand-rolled authorization-code flow, `S256` challenge, `scope=openid`, `redirect_uri` the app origin, `state` checked on
return, token kept in `sessionStorage`. `client_id` is whatever the user types; the mock IdP uses it as the token `sub`.
The IdP base is `VITE_IDP_URL` (default `http://idp.localhost:8000`), the API `VITE_API_URL`
(default `http://api.localhost:8000`) in `env.ts`. The staff SSE client sends the token with `fetch`, because `EventSource`
cannot set headers (`web/staff/src/stream.ts`).

## Mock IdP (`infra/mock-idp/config.json`)

`ghcr.io/navikt/mock-oauth2-server:2.1.10`, `interactiveLogin: false`, one token callback per issuer, expiry 3600 s,
matching any `grant_type`:

| Issuer id | Claims issued |
|---|---|
| `customer` | `sub=${clientId}`, `email=${clientId}@example.test`, `aud=["booking"]` |
| `staff` | `sub=${clientId}`, `email=${clientId}@bank.test`, `roles=["staff","manager"]`, `aud=["booking"]` |

Every staff token carries both roles, so the assignment table is the only branch limit. `scripts/tokens.sh` mints tokens with
`grant_type=client_credentials` and `Host: idp.localhost:8000` so the `iss` matches.
