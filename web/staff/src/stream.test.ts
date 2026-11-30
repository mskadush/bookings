import { expect, test, vi } from 'vitest'
import { stream } from './stream'

const body = (text: string) => new Response(new Blob([text]).stream())

test('refetches on connect, on each event, and again after a reconnect', async () => {
  const ac = new AbortController()
  let calls = 0
  const fetchFn = vi.fn(async () => {
    calls++
    if (calls === 3) ac.abort()
    return body(calls === 1 ? ': open\n\ndata: {"event":"RESYNC"}\n\n' : ': open\n\n')
  }) as unknown as typeof fetch
  const sync = vi.fn()
  await stream('http://x/events', 't', sync, ac.signal, { fetchFn, retryMs: 1 })
  // connect 1 + one event + connect 2 + connect 3
  expect(sync).toHaveBeenCalledTimes(4)
})
