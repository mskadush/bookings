import { describe, expect, it } from 'vitest'
import { pageCount, pageOf, slicePage } from './paging'

const fifty = Array.from({ length: 50 }, (_, i) => i + 1)

describe('paging', () => {
  it('counts pages, at least one', () => {
    expect(pageCount(0, 8)).toBe(1)
    expect(pageCount(8, 8)).toBe(1)
    expect(pageCount(9, 8)).toBe(2)
    expect(pageCount(50, 8)).toBe(7)
  })
  it('slices a page, the last one short', () => {
    expect(slicePage(fifty, 1, 8)).toEqual([1, 2, 3, 4, 5, 6, 7, 8])
    expect(slicePage(fifty, 7, 8)).toEqual([49, 50])
    expect(slicePage([], 1, 8)).toEqual([])
  })
  it('refuses a page out of range', () => {
    expect(() => slicePage(fifty, 0, 8)).toThrow(RangeError)
    expect(() => slicePage(fifty, 8, 8)).toThrow(RangeError)
    expect(() => pageCount(5, 0)).toThrow(RangeError)
  })
  it('finds the page of an index', () => {
    expect(pageOf(0, 8)).toBe(1)
    expect(pageOf(7, 8)).toBe(1)
    expect(pageOf(8, 8)).toBe(2)
    expect(pageOf(49, 8)).toBe(7)
  })
})
