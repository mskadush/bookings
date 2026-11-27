import { afterEach, expect, test, vi } from 'vitest'

vi.stubGlobal('sessionStorage', { getItem: () => 't' })
vi.stubGlobal('location', { origin: 'http://test' })
const { confirm } = await import('./api')

afterEach(() => vi.restoreAllMocks())

const reply = (status: number, body: unknown) => new Response(JSON.stringify(body), { status })

test('409 returns the nearby times', async () => {
  vi.stubGlobal('fetch', vi.fn(async () => reply(409, { error: 'slot_taken', nearby: ['2026-12-01T10:30:00Z'] })))
  expect(await confirm('b1', 't1', '2026-12-01T10:00:00Z')).toEqual({ error: 'slot_taken', nearby: ['2026-12-01T10:30:00Z'] })
})

test('one retry of the same body after a network failure', async () => {
  const f = vi.fn().mockRejectedValueOnce(new TypeError('net')).mockResolvedValueOnce(reply(201, { id: 'k7' }))
  vi.stubGlobal('fetch', f)
  expect(await confirm('b1', 't1', 's')).toEqual({ booking: { id: 'k7' } })
  expect(f.mock.calls[0][1].body).toBe(f.mock.calls[1][1].body)
})
