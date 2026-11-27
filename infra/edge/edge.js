// Picks the home region from the tenant claim of the bearer token. Reads the claim only: the signature is checked
// by the API in the region, which also refuses a tenant homed elsewhere. Sees tenant IDs, never personal data.
import fs from 'fs';

const homes = JSON.parse(fs.readFileSync('/etc/nginx/directory.json', 'utf8'));
const FALLBACK = 'uk'; // no token (preflight, health, static): any region answers the same

function tenantOf(r) {
  const m = /^Bearer [\w-]+\.([\w-]+)\./.exec(r.headersIn.Authorization || '');
  if (!m) return null;
  try {
    const claims = JSON.parse(Buffer.from(m[1], 'base64url').toString());
    return claims.tenant || claims.tid || null; // customer tokens carry tenant, Entra staff tokens tid
  } catch (e) {
    return null;
  }
}

function region(r) {
  const tenant = tenantOf(r);
  if (tenant === null) return FALLBACK;
  return homes[tenant] || 'denied';
}

export default { region };
