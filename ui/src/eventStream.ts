export type ServerEvent = { name: string; data: string; id?: string }

export async function readEventStream(
  body: ReadableStream<Uint8Array>,
  signal: AbortSignal,
  onEvent: (event: ServerEvent) => void,
) {
  const reader = body.getReader()
  const cancel = () => { void reader.cancel().catch(() => {}) }
  signal.addEventListener('abort', cancel, { once: true })
  const decoder = new TextDecoder()
  let pending = ''
  let name = ''
  let id: string | undefined
  let data: string[] = []

  function line(value: string) {
    if (value === '') {
      const event = { name, id, data: data.join('\n') }
      name = ''
      id = undefined
      data = []
      onEvent(event)
      return
    }

    const colon = value.indexOf(':')
    const field = colon === -1 ? value : value.slice(0, colon)
    const content = colon === -1 ? '' : value.slice(colon + 1).replace(/^ /, '')
    if (field === 'id' && !content.includes('\0')) id = content
    if (field === 'event') name = content
    if (field === 'data') data.push(content)
  }

  try {
    while (!signal.aborted) {
      const chunk = await reader.read()
      if (chunk.done || signal.aborted) break
      pending += decoder.decode(chunk.value, { stream: true })
      const lines = pending.split(/\r\n|\n|\r(?!$)/)
      pending = lines.pop() ?? ''
      for (const value of lines) {
        if (signal.aborted) break
        line(value)
      }
    }
    if (!signal.aborted && pending === '\r') line('')
  } finally {
    signal.removeEventListener('abort', cancel)
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}
