// Groups dated items into Monday-start local weeks, for paging the opening hours one week at a time.
import { addDays, dateKey, startOfWeek } from './calendar'

export type Week<T> = { start: Date; end: Date; items: T[] }

/**
 * One entry per week from the week holding windowFrom to the week holding windowTo, empty weeks included.
 * An item belongs to the week of its local start day, so an item starting Sunday 23:00 is in that week and one
 * starting Monday 00:00 is in the next. An item starting outside the window (a span that began earlier) is
 * placed in the nearest edge week. Items inside a week are ordered by start.
 */
export function groupWeeks<T extends { from: string }>(items: readonly T[], windowFrom: Date, windowTo: Date): Week<T>[] {
  if (windowTo < windowFrom) throw new RangeError('window ends before it starts')
  const weeks: Week<T>[] = []
  const lastKey = dateKey(startOfWeek(windowTo))
  for (let s = startOfWeek(windowFrom); dateKey(s) <= lastKey; s = addDays(s, 7)) {
    weeks.push({ start: s, end: addDays(s, 6), items: [] })
  }
  const first = dateKey(weeks[0]!.start)
  const last = dateKey(weeks[weeks.length - 1]!.start)
  for (const item of [...items].sort((a, b) => Date.parse(a.from) - Date.parse(b.from))) {
    const key = dateKey(startOfWeek(new Date(item.from)))
    const at = key < first ? 0 : key > last ? weeks.length - 1 : weeks.findIndex((w) => dateKey(w.start) === key)
    weeks[at]!.items.push(item)
  }
  return weeks
}

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

/** "23–29 Nov 2026", "30 Nov – 6 Dec 2026", "28 Dec 2026 – 3 Jan 2027". */
export function weekLabel(week: { start: Date; end: Date }): string {
  const { start: a, end: b } = week
  const mon = (d: Date) => MONTHS[d.getMonth()]!
  if (a.getFullYear() !== b.getFullYear()) {
    return `${a.getDate()} ${mon(a)} ${a.getFullYear()} – ${b.getDate()} ${mon(b)} ${b.getFullYear()}`
  }
  if (a.getMonth() !== b.getMonth()) return `${a.getDate()} ${mon(a)} – ${b.getDate()} ${mon(b)} ${b.getFullYear()}`
  return `${a.getDate()}–${b.getDate()} ${mon(b)} ${b.getFullYear()}`
}
