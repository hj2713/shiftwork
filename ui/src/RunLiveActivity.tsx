import { useEffect, useRef, useState } from 'react'
import { streamRunEvents } from './api'
import type { RunStatus, RunStreamEvent, RuntimePhase, TaskRun } from './types'
import { RunProgressHistory } from './RunProgressHistory'
import { RunApprovals } from './RunApprovals'
import { ReadOnlyPreparation } from './Phase4RunControls'
import { RunSpillLog, spillSize } from './RunSpillLog'
import { Badge, labelFor } from './WorkspaceControls'

type Delta = Extract<RunStreamEvent, { type: 'run.delta' }>
type ToolEvent = Extract<RunStreamEvent, { type: 'run.tool_call' }>
type Step = ToolEvent & { spills: ToolEvent[]; lastSequence: number }
const finished = new Set<RunStatus>(['SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT'])
const phases: Record<RuntimePhase, string> = {
  CONNECTING: 'Connecting runtime', THINKING: 'Thinking', PLANNING: 'Planning',
  EDITING: 'Editing workspace', RUNNING_COMMAND: 'Running command', CALLING_TOOL: 'Calling tool',
  AWAITING_APPROVAL: 'Awaiting approval', RESUMING: 'Resuming session', COMPLETED: 'Finishing run',
}
const categories: Record<string, string> = {
  read: 'Workspace read', search: 'Workspace read', edit: 'File edit', write: 'File edit',
  execute: 'Command', command: 'Command', protected_path: 'Approval request',
  permission: 'Approval request', plan: 'Planning', think: 'Thinking',
}

function toolCategory(step: Step) {
  const name = step.toolName
  if (name === 'shiftwork_request_approval') return 'Approval request'
  if (step.category && Object.hasOwn(categories, step.category)) return categories[step.category]
  if (name.startsWith('shiftwork_')) return 'Shiftwork tool'
  if (name === 'gmail_search_recent') return 'Connected tool · Gmail read'
  if (['bash', 'exec_command', 'run_terminal_cmd', 'terminal'].includes(name.toLowerCase())) return 'Command'
  if (['edit', 'write', 'apply_patch'].includes(name.toLowerCase())) return 'File edit'
  if (['glob', 'grep', 'read', 'read_file', 'list_directory'].includes(name.toLowerCase())) return 'Workspace read'
  return 'Tool call'
}

function mergeStep(steps: Map<string, Step>, event: ToolEvent) {
  const key = event.stepId ? `step:${event.stepId}` : `event:${event.sequence}`
  const previous = steps.get(key)
  if (previous && event.sequence <= previous.lastSequence) return steps
  const spills = previous?.spills ?? []
  const next = new Map(steps)
  next.set(key, {
    ...previous, ...event,
    sequence: previous?.sequence ?? event.sequence,
    lastSequence: event.sequence,
    toolName: event.toolName === 'Tool' && previous ? previous.toolName : event.toolName,
    summary: event.summary || previous?.summary || '',
    spills: event.spillId && !spills.some((spill) => spill.spillId === event.spillId) ? [...spills, event] : spills,
  })
  return next
}

type ActivityProps = {
  token: string; companyId: string
  run: Pick<TaskRun, 'id' | 'status' | 'outputText' | 'runtimePhase' | 'pendingApprovalId'> &
    Partial<Pick<TaskRun, 'cancelRequested'>>
  onTerminal?: () => void
  includeHistory?: boolean
}

export function RunLiveActivity(props: ActivityProps) {
  return <RunActivity key={props.run.id} {...props} />
}

function RunActivity({ token, companyId, run, onTerminal, includeHistory = false }: ActivityProps) {
  const terminalRun = finished.has(run.status)
  const active = run.status === 'RUNNING' || run.status === 'AWAITING_APPROVAL'
  const streamable = active || run.status === 'QUEUED' || run.status === 'AWAITING_LOCAL_RUNNER'
  const [startedLive, setStartedLive] = useState(streamable)
  useEffect(() => { if (streamable) setStartedLive(true) }, [streamable])
  const [state, setState] = useState<'Connecting' | 'Streaming' | 'Reconnecting' | 'Completed' | 'Unavailable'>('Connecting')
  const [lifecycle, setLifecycle] = useState<Extract<RunStreamEvent, { type: 'run.status' | 'run.started' }>>()
  const [approvalId, setApprovalId] = useState<string>()
  const [decisionNotice, setDecisionNotice] = useState<{ approvalId?: string; message: string }>()
  const [events, setEvents] = useState<Delta[]>([])
  const [steps, setSteps] = useState<Map<string, Step>>(() => new Map())
  const [final, setFinal] = useState<Extract<RunStreamEvent, { type: 'run.completed' }>>()
  const [retry, setRetry] = useState(0)
  const [showHistory, setShowHistory] = useState(false)
  const [openSpill, setOpenSpill] = useState<string>()
  const shouldStream = streamable || startedLive || showHistory
  const { id } = run
  const terminal = useRef(onTerminal)
  terminal.current = onTerminal
  useEffect(() => {
    if (terminalRun && state === 'Unavailable') terminal.current?.()
  }, [terminalRun, state])

  useEffect(() => {
    if (!shouldStream) return
    return streamRunEvents(token, companyId, id, {
      onOpen: () => setState('Streaming'),
      onRetry: () => setState('Reconnecting'),
      onError: () => setState('Unavailable'),
      onEvent(event) {
        if (event.type === 'run.completed') {
          setFinal(event)
          setState('Completed')
          terminal.current?.()
        } else if (event.type === 'run.status' || event.type === 'run.started') {
          setLifecycle(event)
          setApprovalId(event.type === 'run.status' ? event.approvalId : undefined)
        } else if (event.type === 'run.delta') {
          setEvents((previous) => previous.some((item) => item.sequence === event.sequence && item.text === event.text)
            ? previous : [...previous, event].sort((a, b) => a.sequence - b.sequence))
        } else if (event.type === 'run.tool_call') {
          setSteps((previous) => mergeStep(previous, event))
        }
      },
    })
  }, [shouldStream, companyId, id, retry, token])

  const streamed = events.map((event) => event.text).join('')
  const output = final?.outputText ?? (terminalRun ? run.outputText ?? streamed : streamed || run.outputText)
  const observedStatus = terminalRun ? run.status : lifecycle?.status ?? run.status
  const awaitingApproval = observedStatus === 'AWAITING_APPROVAL' && state !== 'Completed' && !run.cancelRequested
  const phase = terminalRun || finished.has(observedStatus) ? undefined
    : lifecycle?.runtimePhase ?? (observedStatus === run.status ? run.runtimePhase : undefined)
  const requestId = approvalId ?? run.pendingApprovalId ?? undefined
  const usage = final?.usage
  const offerHistory = includeHistory && terminalRun && !shouldStream
  const statusText = state === 'Unavailable' ? 'Run activity unavailable.'
    : state === 'Reconnecting' ? 'Reconnecting to run activity…'
      : state === 'Completed' ? 'Activity complete'
        : awaitingApproval ? 'Awaiting approval'
          : phase ? phases[phase]
            : terminalRun || finished.has(observedStatus) ? 'Loading final run activity…'
              : state === 'Connecting' ? 'Connecting to run activity…'
                : observedStatus === 'RUNNING' ? 'Runtime active' : labelFor(observedStatus)
  const groups: { key: string; category: string; entries: [string, Step][] }[] = []
  for (const entry of [...steps].sort(([, a], [, b]) => a.sequence - b.sequence)) {
    const category = toolCategory(entry[1])
    const previous = groups.at(-1)
    if (previous?.category === category && !entry[1].stepId && !previous.entries[0][1].stepId) previous.entries.push(entry)
    else groups.push({ key: entry[0], category, entries: [entry] })
  }

  return (shouldStream || offerHistory || output || awaitingApproval) ? <section className="work-stack" aria-label="Run activity">
    <h3>Run activity</h3>
    {offerHistory && <div><button className="action-button" type="button" onClick={() => setShowHistory(true)}>Load run activity</button></div>}
    {shouldStream && <div className="work-actions">
      <p className="work-meta" role="status">{statusText}</p>
      {state === 'Unavailable' && <button className="action-button" type="button" onClick={() => {
        setState('Connecting')
        setRetry((attempt) => attempt + 1)
      }}>Reconnect live stream</button>}
    </div>}
    <RunProgressHistory token={token} companyId={companyId} runId={id} live={streamable && state !== 'Completed'} />
    {decisionNotice && <p role="status">{decisionNotice.message}</p>}
    {awaitingApproval && (!decisionNotice || decisionNotice.approvalId !== requestId) && <ReadOnlyPreparation key={`prep-${requestId ?? id}`}
      token={token} companyId={companyId} runId={id} approvalId={requestId} />}
    {awaitingApproval && <RunApprovals key={requestId ?? id} token={token} companyId={companyId}
      runId={id} approvalId={requestId} onDecision={(message) => setDecisionNotice({ approvalId: requestId, message })} />}
    {groups.length > 0 && <ol className="work-list run-steps" aria-label="Run steps">{groups.map(({ key, category, entries }) =>
      <li className="work-panel work-stack" key={key}>
        <h4>{category}</h4>
        <ul className="work-list">{entries.map(([stepKey, step]) => <li className="run-step-call" key={stepKey}>
          <div className="work-actions">
            <Badge value={step.toolName} />
            {step.stepStatus && <Badge value={labelFor(step.stepStatus)} />}
          </div>
          {step.summary && <p className="work-prose">{step.summary}</p>}
          {step.preview && !step.spillId && <pre className="work-prose run-output">{step.preview}</pre>}
          {step.spills.map((spill) => <div key={spill.spillId} className="work-stack">
            {spill.preview && <pre className="work-prose run-output">{spill.preview}</pre>}
            <div><button className="action-button" type="button" onClick={() => setOpenSpill(spill.spillId)}>
              View full log{spill.spillByteSize != null && ` (${spillSize(spill.spillByteSize)})`}
            </button></div>
          </div>)}
        </li>)}</ul>
      </li>)}</ol>}
    {output && <div className="work-stack">
      <h4 className="run-output-heading">Output</h4>
      <pre className="work-prose run-output">{output}</pre>
    </div>}
    {usage && (usage.inputTokens != null || usage.outputTokens != null) && <p className="work-meta">
      {[usage.inputTokens != null && `${usage.inputTokens.toLocaleString()} input tokens`,
        usage.outputTokens != null && `${usage.outputTokens.toLocaleString()} output tokens`].filter(Boolean).join(' · ')}
    </p>}
    {openSpill && <RunSpillLog key={openSpill} token={token} companyId={companyId} runId={id} spillId={openSpill} onClose={() => setOpenSpill(undefined)} />}
  </section> : null
}
