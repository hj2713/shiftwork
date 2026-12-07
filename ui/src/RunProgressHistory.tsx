import { useCallback } from 'react'
import { fetchRunCheckpoints, fetchRunMemoryCitations, fetchRunWatchdog } from './api'
import { usePhase4Snapshot } from './phase4Data'
import type { WatchdogIntervention } from './phase5Types'
import { codeDate, labelFor } from './WorkspaceControls'

const triggers: Record<WatchdogIntervention['triggerKind'], string> = {
  NO_PROGRESS_LOOP: 'repeated failures or stalled progress',
  BUDGET_BURN: 'high spending',
  GOAL_DRIFT: 'work drifting from the goal',
}
const actions: Record<WatchdogIntervention['actionTaken'], string> = {
  STEER_HINT: 'The Watchdog flagged the run for a course correction.',
  ESCALATE_PAUSE: 'The Watchdog paused the run for review.',
  HALT_SNAPSHOT: 'The Watchdog stopped the run.',
}

export function RunProgressHistory({ token, companyId, runId, live }: {
  token: string; companyId: string; runId: string; live: boolean
}) {
  const loadInterventions = useCallback((signal: AbortSignal) => fetchRunWatchdog(token, companyId, runId, signal)
    .then((items) => items.filter((item) => item.companyId === companyId && item.runId === runId)), [token, companyId, runId])
  const loadCheckpoints = useCallback((signal: AbortSignal) => fetchRunCheckpoints(token, companyId, runId, signal)
    .then((items) => items.filter((item) => item.companyId === companyId && item.runId === runId)), [token, companyId, runId])
  const loadCitations = useCallback((signal: AbortSignal) => fetchRunMemoryCitations(token, companyId, runId, signal)
    .then((items) => items.filter((item) => item.runId === runId)), [token, companyId, runId])
  const citations = usePhase4Snapshot(loadCitations, live ? 10000 : undefined)
  const interventions = usePhase4Snapshot(loadInterventions, live ? 5000 : undefined)
  const checkpoints = usePhase4Snapshot(loadCheckpoints, live ? 10000 : undefined)

  return <>
    {Boolean(citations?.length) && <ul className="work-list work-meta" aria-label="Recalled context">
      {citations?.map((item) => <li className="phase5-text" key={`${item.itemKind}:${item.itemId}`}>
        {item.itemKind === 'SKILL' ? 'Recalled playbook' : 'Recalled memory'} · {item.title || item.keyOrSlug || 'Untitled'}
      </li>)}
    </ul>}
    {Boolean(interventions?.length) && <div className="work-stack">
      <h4>Progress Watchdog</h4>
      <ul className="work-list" aria-live="polite" aria-relevant="additions">
        {interventions?.map((item) => <li key={item.id} className="work-warning work-stack">
          <strong>{actions[item.actionTaken]}</strong>
          <p>Detected {triggers[item.triggerKind]}.{item.checkpointId && ' A checkpoint was recorded.'}</p>
          <time className="work-meta" dateTime={item.createdAt}>{codeDate(item.createdAt)}</time>
        </li>)}
      </ul>
    </div>}
    {Boolean(checkpoints?.length) && <details className="work-details">
      <summary>Saved checkpoints ({checkpoints?.length})</summary>
      <ul className="work-list">{checkpoints?.map((item) => <li key={item.id} className="work-row">
        <strong>Turn {item.turnNumber}</strong>
        {item.engineId && /^[a-z][a-z0-9-]{0,47}$/.test(item.engineId) && <span>{labelFor(item.engineId)}</span>}
        <time className="work-meta" dateTime={item.createdAt}>{codeDate(item.createdAt)}</time>
      </li>)}</ul>
    </details>}
  </>
}
