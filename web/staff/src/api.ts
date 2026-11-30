import { API } from './env'
import { token } from './auth'

export type Booking = {
  id: string; advisorId: string; typeId: string; start: string; end: string; status: string; version: number
}

type Page<T> = { items: T[]; page: number; size: number; total: number }

// the server pages every list; ask for the most it allows so a screen is not cut short
const ALL = 'size=200'

const headers = () => ({ Authorization: `Bearer ${token()}`, 'Content-Type': 'application/json' })

/** Bookings overlapping [from, to); the caller passes the bounds of the local day as instants. */
export async function calendar(branch: string, from: Date, to: Date): Promise<Booking[]> {
  const q = new URLSearchParams({ from: from.toISOString(), to: to.toISOString(), size: '200' })
  const r = await fetch(`${API}/staff/branches/${branch}/calendar?${q}`, { headers: headers() })
  if (!r.ok) throw new Error(`calendar: ${r.status}`)
  return ((await r.json()) as Page<Booking>).items
}

/**
 * POST with the version the staff member read. Returns null on success, or the server's refusal code on a 409
 * (stale_version when someone changed it first, not_past, not_confirmed, ...).
 */
export async function act(id: string, what: 'cancel' | { status: 'COMPLETED' | 'NO_SHOW' }, version: number): Promise<string | null> {
  const path = what === 'cancel' ? 'cancel' : 'status'
  const body = what === 'cancel' ? { version } : { version, status: what.status }
  const r = await fetch(`${API}/staff/bookings/${id}/${path}`, { method: 'POST', headers: headers(), body: JSON.stringify(body) })
  if (r.status === 409) return String((await r.json()).code)
  if (!r.ok) throw new Error(`${path}: ${r.status}`)
  return null
}

export type Assignment = { branchId: string; permissionSet: string }

/** The caller's staff assignments valid today, ordered by branch. */
export async function me(): Promise<Assignment[]> {
  const r = await fetch(`${API}/staff/me?${ALL}`, { headers: headers() })
  if (!r.ok) throw new Error(`me: ${r.status}`)
  return ((await r.json()) as Page<Assignment>).items
}

/** Manager schedule reads and writes. The ids of items to remove come from the list routes. */
export type Span = { from: string; to: string }
export type Advisor = { id: string; name: string; active: boolean; skills: string[] }
export type Shift = { id: string; kind: 'SHIFT' | 'LEAVE'; from: string; to: string }

async function read<T>(path: string, win: { from: string; to: string }): Promise<T[]> {
  const q = new URLSearchParams({ ...win, size: '200' })
  const r = await fetch(`${API}/staff/branches/${path}?${q}`, { headers: headers() })
  if (!r.ok) throw new Error(`${path}: ${r.status}`)
  return ((await r.json()) as Page<T>).items
}
export const openingHours = (branch: string, win: Span) => read<Span>(`${branch}/opening-hours`, win)
/** Replaces every opening span inside the window from the earliest from to the latest to. */
export const putOpeningHours = async (branch: string, spans: Span[]) => {
  const r = await fetch(`${API}/staff/branches/${branch}/opening-hours`, {
    method: 'PUT', headers: headers(), body: JSON.stringify(spans),
  })
  if (!r.ok) throw new Error(`PUT opening-hours: ${r.status}`)
}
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
export const addLeave = (branch: string, advisor: string, from: string, to: string) =>
  send('POST', `${branch}/advisors/${advisor}/shifts`, { from, to, kind: 'LEAVE' }).then((r) => r!.id)
export const removeLeave = (branch: string, advisor: string, id: string) =>
  send('DELETE', `${branch}/advisors/${advisor}/shifts/${id}`)
