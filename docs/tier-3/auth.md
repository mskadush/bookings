# Auth

Differences from [Tier 1](../tier-1/auth.md).

- One customer IdP and one staff IdP per bank, each a lightweight issuer of mock-oauth2-server (not Entra). In Compose, `mock-idp` serves four issuers: `customer` and `staff`
  (bank-uk), `customer-de` and `staff-de` (bank-de). Tokens carry `tenant` (customer) or a plain `bank` (staff); the bank is resolved from that claim.
- The edge decodes the token payload to read the claim and route (no signature check), so a forged token reaches at most
  the region its own claim names; the API still verifies the signature against that region's issuer.
- Each API refuses a token whose tenant is not homed in its region (`TenantGuard`, in the JWT `validate` block of both
  providers): 401. This also covers a client that bypasses the edge.
- Each region's `CUSTOMER_ISSUER` and `STAFF_ISSUER` (`infra/regions/<region>.env`) name its bank's issuers, so a token from
  the other bank also fails signature and issuer checks.
- Staff assignment, roles and the customer table are per region, in that region's database.
- A region hosts one bank here. Several banks in one region would need one verifier per issuer: not built (open question).
