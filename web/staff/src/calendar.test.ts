import { expect, test } from 'vitest'
import { countByDay, dateKey, dayPart, isDisabled, layoutLanes, monthGrid, monthWindow, startOfWeek, weekDays } from './calendar'

// 1 November 2026 is a Sunday, 30 November a Monday.
test('month grid starts on Monday and holds whole weeks', () => {
  const g = monthGrid(2026, 10)
  expect(g).toHaveLength(6)
  expect(g.every((w) => w.length === 7)).toBe(true)
  expect(g[0]![0]!.key).toBe('2026-10-26')
  expect(g[0]![6]).toEqual({ key: '2026-11-01', day: 1, inMonth: true })
  expect(g[0]![0]!.inMonth).toBe(false)
  expect(g[4]![0]!.key).toBe('2026-11-23')
  expect(g[5]![0]!.key).toBe('2026-11-30')
  expect(g[5]![6]!.key).toBe('2026-12-06')
})

test('month grid with a Sunday start', () => {
  const g = monthGrid(2026, 10, 0)
  expect(g[0]![0]!.key).toBe('2026-11-01')
  expect(g).toHaveLength(5)
})

test('february of a non leap year can fit four rows', () => {
  // 1 February 2027 is a Monday, 28 days
  const g = monthGrid(2027, 1)
  expect(g).toHaveLength(4)
  expect(g[3]![6]!.key).toBe('2027-02-28')
})

test('week start', () => {
  expect(dateKey(startOfWeek(new Date(2026, 10, 29)))).toBe('2026-11-23') // Sunday back to Monday
  expect(dateKey(startOfWeek(new Date(2026, 10, 30)))).toBe('2026-11-30') // Monday stays
  expect(dateKey(startOfWeek(new Date(2026, 10, 29), 0))).toBe('2026-11-29')
  expect(weekDays(new Date(2026, 11, 2)).map(dateKey)).toEqual([
    '2026-11-30', '2026-12-01', '2026-12-02', '2026-12-03', '2026-12-04', '2026-12-05', '2026-12-06',
  ])
})

test('disabled days: past days, and days without free times', () => {
  const counts = { '2026-12-01': 3 }
  expect(isDisabled('2026-11-28', '2026-11-29')).toBe(true)
  expect(isDisabled('2026-11-29', '2026-11-29')).toBe(false)
  expect(isDisabled('2026-12-01', '2026-11-29', counts)).toBe(false)
  expect(isDisabled('2026-12-02', '2026-11-29', counts)).toBe(true)
  expect(isDisabled('2026-11-28', '2026-11-29', { '2026-11-28': 2 })).toBe(true)
})

test('free starts are counted per local day', () => {
  const a = new Date(2026, 11, 1, 9, 0).toISOString()
  const b = new Date(2026, 11, 1, 14, 30).toISOString()
  const c = new Date(2026, 11, 2, 10, 0).toISOString()
  expect(countByDay([a, b, c])).toEqual({ '2026-12-01': 2, '2026-12-02': 1 })
  expect(dayPart(a)).toBe('morning')
  expect(dayPart(b)).toBe('afternoon')
})

test('month window stays within 31 days and skips past months', () => {
  const now = new Date(2026, 10, 29, 10, 0)
  expect(monthWindow(2026, 9, now)).toBeNull()
  const w = monthWindow(2026, 10, now)!
  expect(w.from).toEqual(now)
  expect(w.to).toEqual(new Date(2026, 11, 1))
  const dec = monthWindow(2026, 11, now)!
  expect(dec.from).toEqual(new Date(2026, 11, 1))
  expect(dec.to.getTime() - dec.from.getTime()).toBeLessThanOrEqual(31 * 86_400_000)
})

test('overlapping blocks get lanes, separate ones stay full width', () => {
  const t = (h: number, m = 0) => new Date(2026, 11, 1, h, m).toISOString()
  const lanes = layoutLanes([
    { start: t(9), end: t(10) },
    { start: t(9, 30), end: t(10, 30) },
    { start: t(13), end: t(14) },
  ])
  expect(lanes).toEqual([{ lane: 0, lanes: 2 }, { lane: 1, lanes: 2 }, { lane: 0, lanes: 1 }])
})
