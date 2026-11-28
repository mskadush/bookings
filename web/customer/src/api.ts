import { API } from './env'
import { token } from './auth'

export type Type = { id: string; name: string; durationMinutes: number; skillId: string }
export type Branch = { id: string; name: string }
export type Free = { starts: string[] }
export type Booking = { id: string; branchId: string; start: string; end: string; status: string; version: number }
export type Confirmed = { booking: Booking } | { code: string; nearby: string[] }

const headers = () => ({ Authorization: `Bearer ${token()}`, 'Content-Type': 'application/json' })

async function get<T>(path: string): Promise<T> {
  const r = await fetch(API + path, { headers: headers() })
  if (!r.ok) throw new Error(`${path}: ${r.status}`)
  return r.json()
}

type Page<T> = { items: T[]; page: number; size: number; total: number }

// the server pages every list; ask for the most it allows so the pickers are not cut short
const ALL = 'size=200'

export const types = () => get<Page<Type>>(`/types?${ALL}`).then((p) => p.items)
export const branches = (skill: string) => get<Page<Branch>>(`/branches?skill=${skill}&${ALL}`).then((p) => p.items)
/** Free starts between two instants; the caller passes the bounds of the user's local day. */
export const free = (branch: string, type: string, from: Date, to: Date) =>
  get<Free>(`/branches/${branch}/free?type=${type}&from=${from.toISOString()}&to=${to.toISOString()}`)

/** One confirm. A network failure is retried once with the same body: the server answers a replay with the same booking. */
export async function confirm(branchId: string, typeId: string, start: string): Promise<Confirmed> {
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
    return { code: b.code, nearby: b.nearby ?? [] }
  }
  throw new Error(`confirm: ${r.status}`)
}
