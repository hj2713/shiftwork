import { useEffect, useRef, useState } from 'react'
import { streamRunEvents } from './api'
import type { RunStreamEvent, TaskRun } from './types'
import { Badge } from './WorkspaceControls'

type OutputEvent = Extract<RunStreamEvent, { type: 'run.delta' | 'run.tool_call' }>
const empty: OutputEvent[] = []

export function RunLiveActivity({ token, companyId, run, onTerminal }: {
  token: string; companyId: string; run: Pick<TaskRun, 'id' | 'status' | 'outputText'>; onTerminal?: () => void
}) {
  const active = run.status === 'RUNNING' || run.status === 'AWAITING_APPROVAL'
  const [state, setState] = useState<'Connecting' | 'Streaming' | 'Reconnecting' | 'Completed' | 'Unavailable'>('Connecting')
  const [events, setEvents] = useState<OutputEvent[]>(empty)
  const [final, setFinal] = useState<string | null>(null)
  const [retry, setRetry] = useState(0)
  const { id } = run
  const terminal = useRef(onTerminal)
  terminal.current = onTerminal

  useEffect(() => {
    if (!active) return
    return streamRunEvents(token, companyId, id, {
      onOpen: () => setState('Streaming'),
      onRetry: () => setState('Reconnecting'),
      onError: () => setState('Unavailable'),
      onEvent(event) {
        if (event.type === 'run.completed') {
          setFinal(event.outputText)
          setState('Completed')
          terminal.current?.()
        } else if (event.type === 'run.status' && ['SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT'].includes(event.status)) {
          setState('Completed')
          terminal.current?.()
        } else if (event.type === 'run.delta' || event.type === 'run.tool_call') {
          setEvents((previous) => previous.some((item) => item.sequence === event.sequence)
            ? previous : [...previous, event].sort((a, b) => a.sequence - b.sequence))
        }
      },
    })
  }, [active, companyId, id, retry, token])

  const streamed = events.flatMap((event) => event.type === 'run.delta' ? [event.text] : []).join('')
  const output = active ? final ?? (streamed || run.outputText) : run.outputText ?? final ?? streamed
  const tools = events.filter((event) => event.type === 'run.tool_call')

  return (active || output || tools.length > 0) ? <section className="work-stack" aria-label="Run output">
    {active && <div className="work-actions">
      <p className="work-meta" role="status">{state === 'Unavailable' ? 'Live stream unavailable.' : state}</p>
      {state === 'Unavailable' && <button className="action-button" type="button" onClick={() => {
        setState('Connecting')
        setRetry((attempt) => attempt + 1)
      }}>Reconnect live stream</button>}
    </div>}
    {tools.length > 0 && <div className="work-actions">{tools.map((event) =>
      <Badge key={event.sequence} value={[event.toolName, event.summary].filter(Boolean).join(' · ')} />)}</div>}
    {output && <pre className="work-prose">{output}</pre>}
  </section> : null
}
