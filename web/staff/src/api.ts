import { API } from './env'
import { token } from './auth'

export type Booking = {
  id: number; advisorId: number; typeId: number; start: string; end: string; status: string; version: number
}

const headers = () => ({ Authorization: `Bearer ${token()}`, 'Content-Type': 'application/json' })

export async function calendar(branch: number): Promise<Booking[]> {
  const r = await fetch(`${API}/staff/branches/${branch}/calendar`, { headers: headers() })
  if (!r.ok) throw new Error(`calendar: ${r.status}`)
  return r.json()
}

/** POST with the version the staff member read; 409 means someone changed it first. Returns true on success. */
export async function act(id: number, what: 'cancel' | { status: 'COMPLETED' | 'NO_SHOW' }, version: number) {
  const path = what === 'cancel' ? 'cancel' : 'status'
  const body = what === 'cancel' ? { version } : { version, status: what.status }
  const r = await fetch(`${API}/staff/bookings/${id}/${path}`, { method: 'POST', headers: headers(), body: JSON.stringify(body) })
  if (r.status === 409) return false
  if (!r.ok) throw new Error(`${path}: ${r.status}`)
  return true
}

export type Assignment = { branchId: number; role: string }

/** The caller's staff assignments valid today, ordered by branch. */
export async function me(): Promise<Assignment[]> {
  const r = await fetch(`${API}/staff/me`, { headers: headers() })
  if (!r.ok) throw new Error(`me: ${r.status}`)
  return r.json()
}

/** Manager schedule writes. The API has no list route, so ids come from the create responses. */
async function send(method: string, path: string, body?: unknown): Promise<{ id: number } | null> {
  const r = await fetch(`${API}/staff/branches/${path}`, {
    method, headers: headers(), body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (!r.ok) throw new Error(`${method} ${path}: ${r.status}`)
  return r.status === 201 ? r.json() : null
}
export const addClosure = (branch: number, from: string, to: string, reason: string) =>
  send('POST', `${branch}/closures`, { from, to, reason }).then((r) => r!.id)
export const removeClosure = (branch: number, id: number) => send('DELETE', `${branch}/closures/${id}`)
export const addLeave = (branch: number, advisor: number, from: string, to: string) =>
  send('POST', `${branch}/advisors/${advisor}/shifts`, { from, to, kind: 'LEAVE' }).then((r) => r!.id)
export const removeLeave = (branch: number, advisor: number, id: number) =>
  send('DELETE', `${branch}/advisors/${advisor}/shifts/${id}`)
