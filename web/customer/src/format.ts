import { parseKey } from './calendar'

// The API gives no branch time zone, so every time is shown in the device's own zone, and says which.
export const zone = () => Intl.DateTimeFormat().resolvedOptions().timeZone

export const fmtTime = (iso: string) => new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
export const fmtDay = (iso: string) =>
  new Date(iso).toLocaleDateString([], { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' })
export const fmtDayKey = (key: string) =>
  parseKey(key).toLocaleDateString([], { weekday: 'long', day: 'numeric', month: 'long' })
export const fmtRange = (start: string, end: string) => `${fmtTime(start)} to ${fmtTime(end)}`

/** What the person reads for a refusal code of the booking routes. */
export function refusal(code: string): string {
  switch (code) {
    case 'slot_taken': return 'That time was just taken.'
    case 'one_booking_per_day': return 'You already have a booking that day.'
    case 'stale_version': return 'This booking was changed since you last saw it. Staff may have updated it.'
    case 'not_confirmed': return 'Only a confirmed booking can be changed.'
    case 'booking_not_found': return 'That booking no longer exists.'
    default: return `The bank could not accept that (${code}).`
  }
}

export const isUnauthorised = (e: unknown) => String(e).endsWith(': 401')
