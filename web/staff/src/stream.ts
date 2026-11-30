/**
 * Reads an SSE stream with fetch, because EventSource cannot send an Authorization header.
 * Calls [onSync] on every (re)connect and on every event: the caller refetches the whole calendar,
 * so a missed event (NOTIFY is not durable) never leaves a stale view. Reconnects until aborted.
 */
export async function stream(
  url: string,
  token: string,
  onSync: () => void,
  signal: AbortSignal,
  opts: { fetchFn?: typeof fetch; retryMs?: number } = {},
) {
  const { fetchFn = fetch, retryMs = 1000 } = opts
  while (!signal.aborted) {
    try {
      const r = await fetchFn(url, { headers: { Authorization: `Bearer ${token}` }, signal })
      if (!r.ok || !r.body) throw new Error(`events: ${r.status}`)
      onSync()
      const reader = r.body.pipeThrough(new TextDecoderStream()).getReader()
      let buf = ''
      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
        buf += value
        const frames = buf.split('\n\n')
        buf = frames.pop()!
        // ": open" is a comment frame; only data frames (including {"event":"RESYNC"}) carry events.
        if (frames.some((f) => f.startsWith('data:'))) onSync()
      }
    } catch {
      if (signal.aborted) return
    }
    await new Promise((res) => setTimeout(res, retryMs))
  }
}
