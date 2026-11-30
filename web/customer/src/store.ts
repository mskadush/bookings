import type { Booking } from './api'

// There is no "list my bookings" route, so the bookings this browser made are remembered here, per client id.
export type Saved = Booking & { branchName: string; typeName: string; durationMinutes: number }

const key = (clientId: string) => `bookings:${clientId}`

export function loadSaved(clientId: string): Saved[] {
  const raw = localStorage.getItem(key(clientId))
  return raw === null ? [] : (JSON.parse(raw) as Saved[])
}

function write(clientId: string, list: Saved[]) {
  localStorage.setItem(key(clientId), JSON.stringify(list))
}

/** Adds or replaces by id. */
export function upsert(clientId: string, item: Saved) {
  write(clientId, [...loadSaved(clientId).filter((b) => b.id !== item.id), item])
}

export function forget(clientId: string, id: string) {
  write(clientId, loadSaved(clientId).filter((b) => b.id !== id))
}
