import { describe, expect, it } from 'vitest'
import { groupWeeks, weekLabel } from './weeks'

const at = (d: number, h: number, m = 0) => new Date(2026, 10, d, h, m).toISOString() // November 2026, local time
const span = (d: number, h: number) => ({ from: at(d, h), to: at(d, h + 8) })
// Sunday 29 Nov 2026 to Tuesday 29 Dec 2026: six Monday-start weeks, 23 Nov to 28 Dec
const win = [new Date(2026, 10, 29, 12), new Date(2026, 11, 29, 12)] as const

describe('groupWeeks', () => {
  it('makes a Monday-start week for every week in the window, empty ones too', () => {
    const weeks = groupWeeks([], ...win)
    expect(weeks).toHaveLength(6)
    expect(weeks[0]!.start).toEqual(new Date(2026, 10, 23))
    expect(weeks[0]!.end).toEqual(new Date(2026, 10, 29))
    expect(weeks[5]!.start).toEqual(new Date(2026, 11, 28))
    expect(weeks.every((w) => w.items.length === 0)).toBe(true)
  })
  it('groups spans by week, ordered by start', () => {
    const late = span(26, 13)
    const early = span(24, 9)
    const next = span(2 + 30, 9) // 32 Nov rolls to 2 Dec
    const weeks = groupWeeks([late, next, early], ...win)
    expect(weeks[0]!.items).toEqual([early, late])
    expect(weeks[1]!.items).toEqual([next])
  })
  it('puts a span on a week boundary in the week of its start day', () => {
    const sunNight = { from: at(29, 23), to: at(30, 7) }
    const monMorning = { from: at(30, 0), to: at(30, 8) }
    const weeks = groupWeeks([monMorning, sunNight], ...win)
    expect(weeks[0]!.items).toEqual([sunNight])
    expect(weeks[1]!.items).toEqual([monMorning])
  })
  it('places a span that began before the window in the first week', () => {
    const early = { from: at(10, 9), to: at(24, 9) }
    expect(groupWeeks([early], ...win)[0]!.items).toEqual([early])
  })
  it('refuses a backwards window', () => {
    expect(() => groupWeeks([], win[1], win[0])).toThrow(RangeError)
  })
})

describe('weekLabel', () => {
  it('names a week inside one month', () => {
    expect(weekLabel({ start: new Date(2026, 10, 23), end: new Date(2026, 10, 29) })).toBe('23–29 Nov 2026')
  })
  it('names a week across months and across years', () => {
    expect(weekLabel({ start: new Date(2026, 10, 30), end: new Date(2026, 11, 6) })).toBe('30 Nov – 6 Dec 2026')
    expect(weekLabel({ start: new Date(2026, 11, 28), end: new Date(2027, 0, 3) })).toBe('28 Dec 2026 – 3 Jan 2027')
  })
})
