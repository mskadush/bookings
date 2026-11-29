import { parseKey } from './calendar'

// The API gives no branch time zone, so times are shown in the browser's zone, and the zone is named on screen.
export const zone = () => Intl.DateTimeFormat().resolvedOptions().timeZone

export const fmtTime = (iso: string) => new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
export const fmtStamp = (iso: string) =>
  new Date(iso).toLocaleString([], { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' })
export const fmtDayLong = (key: string) =>
  parseKey(key).toLocaleDateString([], { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' })
export const fmtDayShort = (key: string) => parseKey(key).toLocaleDateString([], { weekday: 'short', day: 'numeric' })
export const fmtSpan = (from: string, to: string) =>
  `${parseKey(from).toLocaleDateString([], { day: 'numeric', month: 'short' })} to ${parseKey(to).toLocaleDateString([], { day: 'numeric', month: 'short', year: 'numeric' })}`
export const minutes = (a: string, b: string) => Math.round((Date.parse(b) - Date.parse(a)) / 60_000)
/** Ids are UUIDs; eight characters tell them apart on screen. */
export const short = (id: string) => id.slice(0, 8)

const STATUS: Record<string, string> = { CONFIRMED: 'Confirmed', CANCELLED: 'Cancelled', COMPLETED: 'Completed', NO_SHOW: 'No-show' }
export const statusText = (s: string) => (s in STATUS ? STATUS[s]! : s)

/** What the staff member reads for a refusal code of the staff booking routes. */
export function refusal(code: string): string {
  switch (code) {
    case 'stale_version': return 'Someone changed this booking first. The calendar has been reloaded.'
    case 'not_past': return 'Only a booking that has ended can be closed.'
    case 'not_confirmed': return 'Only a confirmed booking can be changed.'
    case 'booking_not_found': return 'That booking no longer exists.'
    default: return `The service refused that change (${code}).`
  }
}
