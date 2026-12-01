import { useCallback, useEffect, useState } from 'react'
import {
  deleteAgentToolGrant, deleteToolConnection, fetchAgentToolGrants, fetchGmailAvailable,
  fetchMyToolConnections, startGmailOAuth, upsertAgentToolGrant,
} from './api'
import { settingsPath } from './router'
import type { AgentToolGrant, ToolConnectionSummary } from './types'
import { ActionError, Badge, Dialog, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { useResource } from './workspaceData'

type CompanyToolsProps = { token: string; companyId: string }

export function PersonalTools({ token, companyId }: CompanyToolsProps) {
  const availability = useResource(useCallback((signal) => fetchGmailAvailable(token, companyId, signal), [token, companyId]))
  const connections = useResource(useCallback((signal) => fetchMyToolConnections(token, companyId, signal), [token, companyId]))
  const [banner, setBanner] = useState(() => new URLSearchParams(window.location.search).get('gmail'))
  const [disconnecting, setDisconnecting] = useState<ToolConnectionSummary>()
  const connect = useAction()
  const disconnect = useAction()
  const configured = availability.state.status === 'ready' && availability.state.data.configured
  const accounts = connections.state.status === 'ready'
    ? connections.state.data.filter((account) => account.toolKind === 'GMAIL_READONLY' && account.status !== 'REVOKED') : []

  useEffect(() => {
    const url = new URL(window.location.href)
    if (!url.searchParams.has('gmail')) return
    url.searchParams.delete('gmail')
    window.history.replaceState(window.history.state, '', url.pathname + url.search + url.hash)
  }, [])

  function authorize() {
    setBanner(null)
    void connect.run(async () => {
      const { authorizeUrl } = await startGmailOAuth(token, companyId, window.location.origin)
      const url = new URL(authorizeUrl)
      if (url.protocol !== 'https:' && !(url.protocol === 'http:' && url.origin === window.location.origin)) {
        throw new Error('Invalid sign-in URL')
      }
      return url.href
    }, (url) => window.location.assign(url))
  }

  return <section className="work-panel work-stack">
    <div className="work-heading">
      <div><h2>Personal tools</h2><p className="work-meta">Grant access to each agent from its Permissions page.</p></div>
      {configured && <button type="button" className="action-button" disabled={connect.busy} onClick={authorize}>Connect Gmail (Read-only)</button>}
    </div>
    {banner === 'connected' && <p className="feedback feedback--success" role="status">Gmail connected.</p>}
    {banner === 'error' && <p className="feedback" role="alert">Could not complete Gmail sign-in. Try connecting again.</p>}
    {availability.state.status === 'error' && <LoadError error={availability.state.error} onRetry={availability.reload} />}
    {availability.state.status === 'ready' && !configured && <p className="work-meta">Gmail tool integration is not configured on this server yet.</p>}
    {connections.state.status === 'error' && <LoadError error={connections.state.error} onRetry={connections.reload} />}
    {connections.state.status === 'loading' && <p role="status">Loading personal tools…</p>}
    {accounts.length > 0 && <ul className="work-list">{accounts.map((account) => <li key={account.id} className="work-row">
      <div><h3>{account.accountLabel}</h3><p className="work-meta">Gmail · Read-only</p></div>
      <div className="work-actions">
        <Badge value={account.status === 'CONNECTED' ? 'Connected' : 'Reconnect required'}
          tone={account.status === 'CONNECTED' ? 'success' : 'warning'} />
        <button className="action-button" type="button" aria-label={`Disconnect ${account.accountLabel}`} onClick={() => {
          disconnect.setMessage('')
          setDisconnecting(account)
        }}>Disconnect</button>
      </div>
    </li>)}</ul>}
    {configured && connections.state.status === 'ready' && accounts.length === 0 && <p className="work-meta">No Gmail accounts connected.</p>}
    <ActionError message={connect.message} />
    {disconnecting && <Dialog title="Disconnect Gmail" onClose={() => { if (!disconnect.busy) setDisconnecting(undefined) }}>
      <p>Disconnect {disconnecting.accountLabel} and remove its access from all agents in this company?</p>
      <ActionError message={disconnect.message} />
      <div><button className="primary-button" type="button" disabled={disconnect.busy} onClick={() =>
        void disconnect.run(() => deleteToolConnection(token, companyId, disconnecting.id), () => {
          if (connections.state.status === 'ready') {
            connections.setData(connections.state.data.filter((account) => account.id !== disconnecting.id))
          }
          setBanner(null)
          setDisconnecting(undefined)
        })
      }>Disconnect Gmail</button></div>
    </Dialog>}
  </section>
}

export function AgentToolAccess({ token, companyId, agentId }: CompanyToolsProps & { agentId: string }) {
  const action = useAction()
  const resource = useResource(useCallback(async (signal) => {
    const [connections, grants] = await Promise.all([
      fetchMyToolConnections(token, companyId, signal),
      fetchAgentToolGrants(token, companyId, agentId, signal),
    ])
    return { connections, grants }
  }, [token, companyId, agentId]))
  const data = resource.state.status === 'ready' ? resource.state.data : undefined
  const accounts = data?.connections.filter((account) => account.toolKind === 'GMAIL_READONLY' && account.status !== 'REVOKED') ?? []

  return <section className="work-panel work-stack">
    <h2>Tool access for this agent</h2>
    <p>Only this agent can use the tools granted here. Other agents in this company cannot read your private Gmail.</p>
    {resource.state.status === 'loading' && <p role="status">Loading tool access…</p>}
    {resource.state.status === 'error' && <LoadError error={resource.state.error} onRetry={resource.reload} />}
    {data && (accounts.length === 0 ? <p className="work-meta">
        <WorkspaceLink href={settingsPath(companyId, 'connections')}>Connect Gmail</WorkspaceLink> to grant read-only access.
      </p> : <ul className="work-list">{accounts.map((account) => {
        const grant = data.grants.find((grant) => grant.toolConnectionId === account.id)
        const otherGrants = data.grants.filter((grant) => grant.toolConnectionId !== account.id)
        return <GmailGrantRow key={account.id} account={account} grant={grant} busy={action.busy}
          onSave={(capabilityMask) => void action.run(
            () => upsertAgentToolGrant(token, companyId, agentId, { toolConnectionId: account.id, capabilityMask }),
            (saved) => resource.setData({ ...data, grants: [...otherGrants, saved] }),
          )}
          onRevoke={grant && (() => void action.run(
            () => deleteAgentToolGrant(token, companyId, agentId, grant.id),
            () => resource.setData({ ...data, grants: otherGrants }),
          ))} />
      })}</ul>)}
    <ActionError message={action.message} />
  </section>
}

function GmailGrantRow({ account, grant, busy, onSave, onRevoke }: {
  account: ToolConnectionSummary; grant?: AgentToolGrant; busy: boolean
  onSave: (mask: number) => void; onRevoke?: () => void
}) {
  const [selection, setSelection] = useState<{ grant?: AgentToolGrant; mask: number }>()
  const mask = selection && selection.grant === grant ? selection.mask : grant?.capabilityMask ?? 1
  const connected = account.status === 'CONNECTED'
  return <li className="work-row work-row--stack">
    <div className="work-heading"><div><h3>{account.accountLabel}</h3><p className="work-meta">Gmail · Read-only</p></div>
      <Badge value={grant ? 'Access granted' : 'No access'} tone={grant ? 'success' : undefined} /></div>
    {!connected && <p className="work-warning">Reconnect this Gmail account before granting access.</p>}
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      onSave(mask)
    }}>
      <label>Gmail access level for {account.accountLabel}
        <select value={mask} disabled={!connected || busy}
          onChange={(event) => setSelection({ grant, mask: Number(event.target.value) })}>
          <option value={1}>Metadata only</option>
          <option value={3}>Read messages</option>
        </select>
      </label>
      <div className="work-actions">
        <button className="action-button" disabled={!connected || busy || grant?.capabilityMask === mask}>
          {grant ? 'Save access' : 'Grant access'}
        </button>
        {onRevoke && <button type="button" className="action-button" disabled={busy} onClick={() => {
          setSelection(undefined)
          onRevoke()
        }}>Revoke access</button>}
      </div>
    </form>
  </li>
}
