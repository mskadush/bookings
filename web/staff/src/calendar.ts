// Date math for the hand-rolled calendar. Every date key is a LOCAL calendar day, "YYYY-MM-DD";
// keys compare correctly as strings. Dates are built from year/month/day parts, never by adding
// 24 hours, so a daylight-saving change cannot move a day.

/** Monday. The week starts here in both apps. */
export const WEEK_START = 1
export type WeekStart = 0 | 1 | 2 | 3 | 4 | 5 | 6

const pad = (n: number) => String(n).padStart(2, '0')

export const dateKey = (d: Date): string => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`

/** Local midnight of a key. */
export function parseKey(key: string): Date {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(key)
  if (!m) throw new Error(`bad date key ${key}`)
  return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]))
}

export function addDays(d: Date, n: number): Date {
  return new Date(d.getFullYear(), d.getMonth(), d.getDate() + n)
}

export function addMonths(d: Date, n: number): Date {
  // always lands on the 1st, so a 31st never overflows into the month after
  return new Date(d.getFullYear(), d.getMonth() + n, 1)
}

/** Local midnight of the first day of d's week. */
export function startOfWeek(d: Date, weekStart: WeekStart = WEEK_START): Date {
  const back = (d.getDay() - weekStart + 7) % 7
  return new Date(d.getFullYear(), d.getMonth(), d.getDate() - back)
}

export const weekDays = (d: Date, weekStart: WeekStart = WEEK_START): Date[] => {
  const first = startOfWeek(d, weekStart)
  return Array.from({ length: 7 }, (_, i) => addDays(first, i))
}

export type Cell = { key: string; day: number; inMonth: boolean }

/** The weeks that show a month, each of 7 cells, starting on weekStart. 4 to 6 rows. */
export function monthGrid(year: number, month: number, weekStart: WeekStart = WEEK_START): Cell[][] {
  const first = new Date(year, month, 1)
  const last = new Date(year, month + 1, 0)
  const rows: Cell[][] = []
  for (let day = startOfWeek(first, weekStart); day <= last; day = addDays(day, 7)) {
    rows.push(
      Array.from({ length: 7 }, (_, i) => {
        const d = addDays(day, i)
        return { key: dateKey(d), day: d.getDate(), inMonth: d.getMonth() === month && d.getFullYear() === year }
      }),
    )
  }
  return rows
}

/** The two bounds of one local day. */
export const dayWindow = (key: string): { from: Date; to: Date } => {
  const from = parseKey(key)
  return { from, to: addDays(from, 1) }
}

const MAX_WINDOW_DAYS = 31

/**
 * The window of a month the free-times route can be asked for: from the later of the month start and now, to the
 * month end, cut to the route's 31-day limit. Null when the month is wholly past.
 */
export function monthWindow(year: number, month: number, now: Date): { from: Date; to: Date } | null {
  const end = new Date(year, month + 1, 1)
  if (end <= now) return null
  const start = new Date(year, month, 1)
  const from = start > now ? start : now
  const limit = new Date(from.getTime() + MAX_WINDOW_DAYS * 86_400_000)
  return { from, to: end < limit ? end : limit }
}

/** Free starts per local day. */
export function countByDay(starts: string[]): Record<string, number> {
  const out: Record<string, number> = {}
  for (const s of starts) {
    const k = dateKey(new Date(s))
    out[k] = k in out ? out[k]! + 1 : 1
  }
  return out
}

/** A day cannot be chosen when it is before today, or when a count map is given and the day has none. */
export function isDisabled(key: string, today: string, counts?: Record<string, number>): boolean {
  if (key < today) return true
  return counts !== undefined && !counts[key]
}

export const dayPart = (iso: string): 'morning' | 'afternoon' => (new Date(iso).getHours() < 12 ? 'morning' : 'afternoon')

/** Minutes since local midnight of the day containing `ref`, clamped to that day. */
export function minutesIntoDay(iso: string, dayKey: string): number {
  const ms = new Date(iso).getTime() - parseKey(dayKey).getTime()
  return Math.min(Math.max(ms / 60_000, 0), 24 * 60)
}

export type Lane = { lane: number; lanes: number }

/** Side-by-side lanes for overlapping blocks: each cluster of overlaps shares its widest lane count. */
export function layoutLanes(items: { start: string; end: string }[]): Lane[] {
  const order = items.map((_, i) => i).sort((a, b) => Date.parse(items[a]!.start) - Date.parse(items[b]!.start))
  const out: Lane[] = items.map(() => ({ lane: 0, lanes: 1 }))
  let cluster: number[] = []
  let clusterEnd = -Infinity
  let laneEnds: number[] = []
  const close = () => {
    for (const i of cluster) out[i]!.lanes = laneEnds.length
    cluster = []
    laneEnds = []
  }
  for (const i of order) {
    const s = Date.parse(items[i]!.start)
    const e = Date.parse(items[i]!.end)
    if (s >= clusterEnd) close()
    let lane = laneEnds.findIndex((end) => end <= s)
    if (lane < 0) lane = laneEnds.length
    laneEnds[lane] = e
    out[i]!.lane = lane
    cluster.push(i)
    clusterEnd = Math.max(clusterEnd, e)
  }
  close()
  return out
}
