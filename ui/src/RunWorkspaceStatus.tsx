import type { RunWorkspace, TaskRun } from './types'
import { Badge } from './WorkspaceControls'

const workspaceLabels: Record<RunWorkspace['state'], string> = {
  PENDING: 'Workspace pending',
  WAITING_SLOT: 'Waiting for workspace slot',
  PROVISIONING: 'Preparing isolated workspace',
  READY: 'Isolated workspace ready',
  COMPLETED_UNMERGED: 'Run branch retained',
  MERGED: 'Run branch merged',
  PRUNED: 'Run workspace cleaned up',
  FAILED: 'Workspace failed',
}

export function RunWorkspaceStatus({ run, compact = false }: { run: TaskRun; compact?: boolean }) {
  const workspace = run.workspace
  if (!workspace?.state) return null
  const { state, runBranch, baseBranch, baseCommitSha } = workspace
  if (state === 'WAITING_SLOT' && run.status !== 'QUEUED' && run.status !== 'AWAITING_LOCAL_RUNNER') return null
  if (state === 'PENDING' && run.status === 'QUEUED_NO_CONNECTION') return null
  const tone = state === 'READY' || state === 'COMPLETED_UNMERGED' ? 'success' : state === 'FAILED' ? 'warning' : undefined
  return <div className={compact ? 'work-meta' : 'run-workspace-details'}>
    <div className="work-actions" aria-live={compact ? undefined : 'polite'}><Badge value={workspaceLabels[state]} tone={tone} />
      {compact && runBranch && <code>{runBranch}</code>}
    </div>
    {!compact && (runBranch || baseBranch || baseCommitSha) && <dl className="work-definition">
      {runBranch && <div><dt>Run branch</dt><dd><code>{runBranch}</code></dd></div>}
      {(baseBranch || baseCommitSha) && <div><dt>Base reference</dt><dd>
        {baseBranch && <code>{baseBranch}</code>}{baseBranch && baseCommitSha && ' · '}
        {baseCommitSha && <code title={baseCommitSha}>{baseCommitSha.slice(0, 12)}</code>}
      </dd></div>}
    </dl>}
  </div>
}
