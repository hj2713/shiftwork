import { useCallback, useEffect, useId, useState } from 'react'
import { fetchCompanyWorkspace, pruneCompanyWorkspace, updateWorkspaceConcurrency } from './api'
import { ActionError, Badge, Dialog, useAction } from './WorkspaceControls'
import { useResource } from './workspaceData'

export function CompanyGitWorkspace({ token, companyId }: { token: string; companyId: string }) {
  const titleId = useId()
  const { state, reload, setData } = useResource(useCallback((signal) => fetchCompanyWorkspace(token, companyId, signal), [token, companyId]))
  const action = useAction()
  const [cleaning, setCleaning] = useState(false)
  const [notice, setNotice] = useState('')
  const workspace = state.status === 'ready' ? state.data : null
  const pending = workspace?.readiness === 'PENDING'
  const ready = workspace?.readiness === 'READY'
  const error = !ready && !pending && state.status !== 'loading'

  useEffect(() => {
    if (!pending) return
    const timer = window.setTimeout(reload, 3000)
    return () => window.clearTimeout(timer)
  }, [pending, reload])

  return <section className="settings-meta work-stack" aria-labelledby={titleId}>
    <div className="work-heading">
      <h2 id={titleId}>Git workspace</h2>
      <Badge value="Shiftwork Managed Workspace (Git)" />
    </div>
    <p className="work-meta">Connecting an external GitHub repository is optional and can be done later.</p>
    {(pending || state.status === 'loading') && <p role="status">Preparing the company’s Git workspace…</p>}
    {error && <p className="work-warning" role="alert">The company’s Git workspace is unavailable. Try again to check its status.</p>}
    {ready && <dl className="work-definition">
      <div><dt>Status</dt><dd><Badge value="Ready" tone="success" /></dd></div>
      {workspace.defaultBranch && <div><dt>Base branch</dt><dd><code>{workspace.defaultBranch}</code></dd></div>}
      <div><dt>Commits</dt><dd>{workspace.commitCount}</dd></div>
      <div><dt>Run slots</dt><dd>{workspace.activeRunCount} of {workspace.maxConcurrentRuns} in use</dd></div>
      {workspace.waitingSlotCount > 0 && <div><dt>Waiting for a slot</dt><dd>{workspace.waitingSlotCount}</dd></div>}
    </dl>}
    {ready && <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const limit = Number(new FormData(event.currentTarget).get('limit'))
      setNotice('')
      void action.run(() => updateWorkspaceConcurrency(token, companyId, limit), (updated) => {
        setData(updated)
        setNotice('Run limit saved.')
      }, 'Could not save the run limit. Try again.')
    }}>
      <label>Maximum concurrent runs<input key={workspace.maxConcurrentRuns} name="limit"
        type="number" min={1} max={16} required defaultValue={workspace.maxConcurrentRuns} /></label>
      <div className="work-actions">
        <button className="action-button" disabled={action.busy}>Save run limit</button>
        <button className="action-button" type="button" disabled={action.busy} onClick={() => {
          action.setMessage('')
          setCleaning(true)
        }}>Clean up stale worktrees</button>
      </div>
    </form>}
    {notice && <p role="status">{notice}</p>}
    {!cleaning && <ActionError message={action.message} />}
    {cleaning && <Dialog title="Clean up stale worktrees" onClose={() => { if (!action.busy) setCleaning(false) }}>
      <p>Remove temporary worktrees that Shiftwork no longer needs.</p>
      <ActionError message={action.message} />
      <div><button className="primary-button" type="button" disabled={action.busy} onClick={() => {
        void action.run(() => pruneCompanyWorkspace(token, companyId), ({ prunedCount }) => {
          setCleaning(false)
          setNotice(prunedCount === 0 ? 'No stale worktrees to clean up.'
            : `Removed ${prunedCount} stale worktree${prunedCount === 1 ? '' : 's'}.`)
          reload()
        }, 'Could not clean up stale worktrees. Try again.')
      }}>Confirm cleanup</button></div>
    </Dialog>}
    {(ready || error) && <div><button className="action-button" type="button" onClick={reload}>
      {error ? 'Retry workspace setup' : 'Refresh workspace'}
    </button></div>}
  </section>
}
