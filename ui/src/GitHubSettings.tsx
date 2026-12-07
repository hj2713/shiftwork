import { useCallback, useState } from 'react'
import { connectGitHubIntegration, disconnectGitHubIntegration, fetchGitHubIntegration, updateGitHubPreferences } from './api'
import type { GitHubPreferences } from './phase5Types'
import { ActionError, Badge, Dialog, LoadError, useAction } from './WorkspaceControls'
import { useResource } from './workspaceData'

export function GitHubSettings({ token, companyId }: { token: string; companyId: string }) {
  const integration = useResource(useCallback((signal) => fetchGitHubIntegration(token, companyId, signal), [token, companyId]))
  const [editing, setEditing] = useState(false)
  const [confirming, setConfirming] = useState(false)
  const action = useAction()
  const status = integration.state.status === 'ready' ? integration.state.data : undefined
  const installation = status?.connected ? status.installation : undefined

  return <section className="work-page work-stack">
    <h1>GitHub App</h1>
    <section className="work-panel work-stack" aria-label="Repository connection">
      {integration.state.status === 'loading' && <p role="status">Checking GitHub connection…</p>}
      {integration.state.status === 'error' && <LoadError error={integration.state.error} onRetry={integration.reload} />}
      {status?.connected === false && <>
        <div><Badge value="Disconnected" /></div>
        <p>Connect a repository after installing the Shiftwork GitHub App and granting it access to that repository.</p>
        <div><button type="button" className="primary-button" onClick={() => setEditing(true)}>Bind installed app</button></div>
      </>}
      {installation && <>
        <div><Badge value="Connected" tone="success" /></div>
        <dl className="work-definition phase5-text">
          <div><dt>Repository</dt><dd>{installation.repoFullName}</dd></div>
          <div><dt>Base branch</dt><dd>{installation.defaultBaseBranch}</dd></div>
          <div><dt>Open PR on Approve &amp; Merge</dt><dd>{installation.openPrOnApprove ? 'Enabled' : 'Off'}</dd></div>
          <div><dt>Push run branches</dt><dd>{installation.autoPushRunBranches ? 'Enabled' : 'Off'}</dd></div>
        </dl>
        <div className="work-actions">
          <button type="button" className="action-button" onClick={() => setEditing(true)}>Edit repository settings</button>
          <button type="button" className="action-button" onClick={() => {
          action.setMessage('')
          setConfirming(true)
        }}>Disconnect GitHub</button></div>
      </>}
    </section>
    {editing && <GitHubEditor token={token} companyId={companyId} installation={installation}
      onClose={() => setEditing(false)} onSaved={(saved) => {
        integration.setData({ connected: true, installation: saved })
        setEditing(false)
      }} />}
    {confirming && <Dialog title="Disconnect GitHub?" onClose={() => setConfirming(false)}>
      <div className="work-stack">
        <p>Disconnect this repository from the company and switch back to a Shiftwork-managed workspace.</p>
        <ActionError message={action.message} />
        <div><button type="button" className="action-button" disabled={action.busy} onClick={() =>
          void action.run(() => disconnectGitHubIntegration(token, companyId), () => {
            integration.setData({ connected: false })
            setConfirming(false)
          }, 'Could not disconnect GitHub. Try again.')
        }>Confirm disconnect</button></div>
      </div>
    </Dialog>}
  </section>
}

function GitHubEditor({ token, companyId, installation, onClose, onSaved }: {
  token: string; companyId: string; installation?: GitHubPreferences
  onClose: () => void; onSaved: (installation: GitHubPreferences) => void
}) {
  const action = useAction()
  return <Dialog title={installation ? 'Edit GitHub repository settings' : 'Bind a GitHub App installation'} onClose={onClose}>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const fields = new FormData(event.currentTarget)
      const id = Number(fields.get('installationId'))
      const preferences: GitHubPreferences = {
        repoFullName: String(fields.get('repoFullName')).trim(),
        defaultBaseBranch: String(fields.get('defaultBaseBranch')).trim(),
        openPrOnApprove: fields.has('openPrOnApprove'),
        autoPushRunBranches: fields.has('autoPushRunBranches'),
      }
      if (!/^[a-zA-Z0-9_.-]+\/[a-zA-Z0-9_.-]+$/.test(preferences.repoFullName) || !preferences.defaultBaseBranch) {
        action.setMessage('Enter the repository as owner/repository and specify a base branch.')
        return
      }
      if (!installation && (!Number.isSafeInteger(id) || id < 1)) {
        action.setMessage('Enter the numeric ID of the GitHub App installation.')
        return
      }
      void action.run(() => installation ? updateGitHubPreferences(token, companyId, preferences)
        : connectGitHubIntegration(token, companyId, { ...preferences, installationId: id }),
      onSaved, 'Could not save the GitHub repository settings. Check the installation and try again.')
    }}>
      {!installation && <label>GitHub App installation ID<input name="installationId" required inputMode="numeric" pattern="[0-9]+" /></label>}
      <label>Repository (owner/repository)<input name="repoFullName" required defaultValue={installation?.repoFullName} /></label>
      <label>Base branch<input name="defaultBaseBranch" required defaultValue={installation?.defaultBaseBranch ?? 'main'} /></label>
      <label className="work-check"><input type="checkbox" name="openPrOnApprove" defaultChecked={installation?.openPrOnApprove ?? false} />
        Open PR on Approve &amp; Merge</label>
      <label className="work-check"><input type="checkbox" name="autoPushRunBranches" defaultChecked={installation?.autoPushRunBranches ?? false} />
        Push run branches</label>
      <p className="work-meta">These preferences are saved for GitHub sync. Approve &amp; Merge currently merges an existing linked pull request.</p>
      <ActionError message={action.message} />
      <div><button className="primary-button" disabled={action.busy}>{installation ? 'Save repository settings' : 'Bind repository'}</button></div>
    </form>
  </Dialog>
}
