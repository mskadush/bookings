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

/** Manager schedule reads and writes. The ids of items to remove come from the list routes. */
export type Closure = { id: number; from: string; to: string; reason: string }
export type Advisor = { id: number; name: string; active: boolean; skills: number[] }
export type Shift = { id: number; kind: 'SHIFT' | 'LEAVE'; from: string; to: string }

async function read<T>(path: string, win: { from: string; to: string }): Promise<T> {
  const q = new URLSearchParams(win)
  const r = await fetch(`${API}/staff/branches/${path}?${q}`, { headers: headers() })
  if (!r.ok) throw new Error(`${path}: ${r.status}`)
  return r.json()
}
export const closures = (branch: number, win: { from: string; to: string }) => read<Closure[]>(`${branch}/closures`, win)
export const advisors = async (branch: number): Promise<Advisor[]> => {
  const r = await fetch(`${API}/staff/branches/${branch}/advisors`, { headers: headers() })
  if (!r.ok) throw new Error(`advisors: ${r.status}`)
  return r.json()
}
export const shifts = (branch: number, advisor: number, win: { from: string; to: string }) =>
  read<Shift[]>(`${branch}/advisors/${advisor}/shifts`, win)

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
