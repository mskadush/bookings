# Auth

Unchanged from [Tier 1](../tier-1/auth.md): providers, claims, staff assignment, PKCE login and the mock IdP.

One note: the cache holds only branch-wide scheduling data (hours, closures, advisor spans, booking spans), never a customer
or staff identity, and the route is still behind the `customer` provider, so a cache hit exposes nothing a miss would not.
