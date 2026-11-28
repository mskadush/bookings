import { API } from './env'
import { token } from './auth'

export type Booking = {
  id: string; advisorId: string; typeId: string; start: string; end: string; status: string; version: number
}

type Page<T> = { items: T[]; page: number; size: number; total: number }

// the server pages every list; ask for the most it allows so a screen is not cut short
const ALL = 'size=200'

const headers = () => ({ Authorization: `Bearer ${token()}`, 'Content-Type': 'application/json' })

export async function calendar(branch: string): Promise<Booking[]> {
  const r = await fetch(`${API}/staff/branches/${branch}/calendar?${ALL}`, { headers: headers() })
  if (!r.ok) throw new Error(`calendar: ${r.status}`)
  return ((await r.json()) as Page<Booking>).items
}

/** POST with the version the staff member read; 409 means someone changed it first. Returns true on success. */
export async function act(id: string, what: 'cancel' | { status: 'COMPLETED' | 'NO_SHOW' }, version: number) {
  const path = what === 'cancel' ? 'cancel' : 'status'
  const body = what === 'cancel' ? { version } : { version, status: what.status }
  const r = await fetch(`${API}/staff/bookings/${id}/${path}`, { method: 'POST', headers: headers(), body: JSON.stringify(body) })
  if (r.status === 409) return false
  if (!r.ok) throw new Error(`${path}: ${r.status}`)
  return true
}

export type Assignment = { branchId: string; permissionSet: string }

/** The caller's staff assignments valid today, ordered by branch. */
export async function me(): Promise<Assignment[]> {
  const r = await fetch(`${API}/staff/me?${ALL}`, { headers: headers() })
  if (!r.ok) throw new Error(`me: ${r.status}`)
  return ((await r.json()) as Page<Assignment>).items
}

/** Manager schedule reads and writes. The ids of items to remove come from the list routes. */
export type Closure = { id: string; from: string; to: string; reason: string }
export type Advisor = { id: string; name: string; active: boolean; skills: string[] }
export type Shift = { id: string; kind: 'SHIFT' | 'LEAVE'; from: string; to: string }

async function read<T>(path: string, win: { from: string; to: string }): Promise<T[]> {
  const q = new URLSearchParams({ ...win, size: '200' })
  const r = await fetch(`${API}/staff/branches/${path}?${q}`, { headers: headers() })
  if (!r.ok) throw new Error(`${path}: ${r.status}`)
  return ((await r.json()) as Page<T>).items
}
export const closures = (branch: string, win: { from: string; to: string }) => read<Closure>(`${branch}/closures`, win)
export const advisors = async (branch: string): Promise<Advisor[]> => {
  const r = await fetch(`${API}/staff/branches/${branch}/advisors?${ALL}`, { headers: headers() })
  if (!r.ok) throw new Error(`advisors: ${r.status}`)
  return ((await r.json()) as Page<Advisor>).items
}
export const shifts = (branch: string, advisor: string, win: { from: string; to: string }) =>
  read<Shift>(`${branch}/advisors/${advisor}/shifts`, win)

async function send(method: string, path: string, body?: unknown): Promise<{ id: string } | null> {
  const r = await fetch(`${API}/staff/branches/${path}`, {
    method, headers: headers(), body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (!r.ok) throw new Error(`${method} ${path}: ${r.status}`)
  return r.status === 201 ? r.json() : null
}
export const addClosure = (branch: string, from: string, to: string, reason: string) =>
  send('POST', `${branch}/closures`, { from, to, reason }).then((r) => r!.id)
export const removeClosure = (branch: string, id: string) => send('DELETE', `${branch}/closures/${id}`)
export const addLeave = (branch: string, advisor: string, from: string, to: string) =>
  send('POST', `${branch}/advisors/${advisor}/shifts`, { from, to, kind: 'LEAVE' }).then((r) => r!.id)
export const removeLeave = (branch: string, advisor: string, id: string) =>
  send('DELETE', `${branch}/advisors/${advisor}/shifts/${id}`)
