import { API } from './env'
import { token } from './auth'

export type Type = { id: number; name: string; durationMinutes: number; skillId: number }
export type Branch = { id: number; name: string }
export type Free = { timeZone: string; starts: string[] }
export type Booking = { id: number; branchId: number; start: string; end: string; status: string; version: number }
export type Confirmed = { booking: Booking } | { error: string; nearby: string[] }

const headers = () => ({ Authorization: `Bearer ${token()}`, 'Content-Type': 'application/json' })

async function get<T>(path: string): Promise<T> {
  const r = await fetch(API + path, { headers: headers() })
  if (!r.ok) throw new Error(`${path}: ${r.status}`)
  return r.json()
}

export const types = () => get<Type[]>('/types')
export const branches = (skill: number) => get<Branch[]>(`/branches?skill=${skill}`)
export const free = (branch: number, type: number, day: string) =>
  get<Free>(`/branches/${branch}/free?type=${type}&day=${day}`)

/** One confirm. A network failure is retried once with the same body: the server answers a replay with the same booking. */
export async function confirm(branchId: number, typeId: number, start: string): Promise<Confirmed> {
  const send = () =>
    fetch(`${API}/bookings`, { method: 'POST', headers: headers(), body: JSON.stringify({ branchId, typeId, start }) })
  let r: Response
  try {
    r = await send()
  } catch {
    r = await send()
  }
  if (r.status === 201) return { booking: await r.json() }
  if (r.status === 409) {
    const b = await r.json()
    return { error: b.error, nearby: b.nearby ?? [] }
  }
  throw new Error(`confirm: ${r.status}`)
}
