// In-step paging for long pick lists (50 branches, say): fixed page size, 1-based pages.
export const PAGE_SIZE = 8

export function pageCount(total: number, size: number): number {
  if (!Number.isInteger(size) || size < 1) throw new RangeError(`page size must be a positive integer, got ${size}`)
  if (!Number.isInteger(total) || total < 0) throw new RangeError(`total must be a non-negative integer, got ${total}`)
  return Math.max(1, Math.ceil(total / size))
}

export function slicePage<T>(items: readonly T[], page: number, size: number): T[] {
  const last = pageCount(items.length, size)
  if (!Number.isInteger(page) || page < 1 || page > last) throw new RangeError(`page ${page} is outside 1..${last}`)
  return items.slice((page - 1) * size, page * size)
}

/** The page that holds the item at `index`. */
export function pageOf(index: number, size: number): number {
  if (!Number.isInteger(index) || index < 0) throw new RangeError(`index must be a non-negative integer, got ${index}`)
  pageCount(0, size)
  return Math.floor(index / size) + 1
}
