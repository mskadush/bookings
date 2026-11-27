import { IDP } from './env'

// OIDC authorization-code flow with PKCE against the mock IdP. Hand-rolled: about 40 lines, no library.
const ISSUER = `${IDP}/customer`
const REDIRECT = location.origin + '/'
const b64 = (b: ArrayBuffer | Uint8Array) =>
  btoa(String.fromCharCode(...new Uint8Array(b))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
const rand = () => b64(crypto.getRandomValues(new Uint8Array(32)))

export const token = () => sessionStorage.getItem('token')
export const logout = () => sessionStorage.removeItem('token')

/** Sends the browser to the IdP. The client id becomes the token subject in the mock IdP. */
export async function login(clientId: string) {
  const verifier = rand()
  const challenge = b64(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier)))
  const state = rand()
  sessionStorage.setItem('pkce', JSON.stringify({ verifier, state, clientId }))
  const q = new URLSearchParams({
    response_type: 'code', client_id: clientId, redirect_uri: REDIRECT, scope: 'openid',
    state, code_challenge: challenge, code_challenge_method: 'S256',
  })
  location.href = `${ISSUER}/authorize?${q}`
}

/** On return from the IdP, trades the code for a token. Returns the token, or null when not returning. */
export async function finishLogin(): Promise<string | null> {
  const p = new URLSearchParams(location.search)
  const code = p.get('code')
  const saved = JSON.parse(sessionStorage.getItem('pkce') ?? 'null')
  if (!code || !saved || saved.state !== p.get('state')) return token()
  history.replaceState(null, '', REDIRECT)
  sessionStorage.removeItem('pkce')
  const r = await fetch(`${ISSUER}/token`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      grant_type: 'authorization_code', code, redirect_uri: REDIRECT,
      client_id: saved.clientId, code_verifier: saved.verifier,
    }),
  })
  if (!r.ok) throw new Error(`login failed: ${r.status}`)
  const t: string = (await r.json()).access_token
  sessionStorage.setItem('token', t)
  return t
}
