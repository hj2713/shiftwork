import { useCallback, useState } from 'react'
import { bindAgentSecret, deleteAgentMemory, deleteAgentSecret, fetchAgentMemory, fetchAgentSecrets, saveAgentMemory } from './api'
import type { AgentMemoryEntry, AgentSecretSummary } from './types'
import { ActionError, Dialog, LoadError, useAction } from './WorkspaceControls'
import { useResource } from './workspaceData'

type AgentScope = { token: string; companyId: string; agentId: string }

export function AgentSecretsTab({ token, companyId, agentId }: AgentScope) {
  const secrets = useResource(useCallback((signal) => fetchAgentSecrets(token, companyId, agentId, signal), [token, companyId, agentId]))
  const [editing, setEditing] = useState<AgentSecretSummary | 'new'>()
  const [removing, setRemoving] = useState<AgentSecretSummary>()
  const action = useAction()
  function close() {
    if (action.busy) return
    setEditing(undefined)
    setRemoving(undefined)
    action.setMessage('')
  }

  return <section className="work-panel work-stack">
    <div className="work-heading"><h2>Secret bindings</h2>
      <button className="action-button" type="button" onClick={() => setEditing('new')}>Bind secret</button></div>
    <p className="work-meta">Secret values can only be entered or replaced.</p>
    {secrets.state.status === 'loading' && <p role="status">Loading secret bindings…</p>}
    {secrets.state.status === 'error' && <LoadError error={secrets.state.error} onRetry={secrets.reload} />}
    {secrets.state.status === 'ready' && (secrets.state.data.length ? <ul className="work-list">
      {secrets.state.data.map((secret) => <li key={secret.id} className="work-row">
        <strong className="mono">{secret.alias}</strong>
        <div className="work-actions">
          <button type="button" className="action-button" onClick={() => setEditing(secret)}>Replace value</button>
          <button type="button" className="action-button" onClick={() => setRemoving(secret)}>Remove</button>
        </div>
      </li>)}</ul> : <p>No secrets are bound to this agent.</p>)}
    {editing && <Dialog title={editing === 'new' ? 'Bind secret' : 'Replace secret'} onClose={close}>
      <form className="work-form" onSubmit={(event) => {
        event.preventDefault()
        const form = event.currentTarget
        const fields = new FormData(form)
        const alias = String(fields.get('alias')).trim()
        const value = String(fields.get('value'))
        if (!value.trim()) { action.setMessage('Enter a secret value.'); return }
        form.reset()
        void action.run(() => bindAgentSecret(token, companyId, agentId, { alias, value }), () => {
          setEditing(undefined)
          secrets.reload()
        })
      }}>
        <label>Alias<input name="alias" required maxLength={80} pattern="[A-Za-z_][A-Za-z0-9_]{1,79}"
          defaultValue={editing === 'new' ? '' : editing.alias} readOnly={editing !== 'new'} /></label>
        <label>Secret value<input name="value" type="password" autoComplete="new-password" required maxLength={16384} /></label>
        <ActionError message={action.message} />
        <div><button className="primary-button" disabled={action.busy}>Save secret binding</button></div>
      </form>
    </Dialog>}
    {removing && <Dialog title="Remove secret binding" onClose={close}>
      <div className="work-stack"><p>Remove {removing.alias} from this agent?</p>
        <ActionError message={action.message} />
        <div><button type="button" className="primary-button" disabled={action.busy} onClick={() =>
          void action.run(() => deleteAgentSecret(token, companyId, agentId, removing.id), () => {
            setRemoving(undefined)
            secrets.reload()
          })}>Confirm removal</button></div>
      </div>
    </Dialog>}
  </section>
}

export function AgentMemoryTab({ token, companyId, agentId }: AgentScope) {
  const memory = useResource(useCallback((signal) => fetchAgentMemory(token, companyId, agentId, signal), [token, companyId, agentId]))
  const [editing, setEditing] = useState<AgentMemoryEntry | 'new'>()
  const [removing, setRemoving] = useState<AgentMemoryEntry>()
  const action = useAction()
  function close() {
    if (action.busy) return
    setEditing(undefined)
    setRemoving(undefined)
    action.setMessage('')
  }

  return <section className="work-panel work-stack">
    <div className="work-heading"><h2>Working memory</h2>
      <button type="button" className="action-button" onClick={() => setEditing('new')}>Add entry</button></div>
    {memory.state.status === 'loading' && <p role="status">Loading working memory…</p>}
    {memory.state.status === 'error' && <LoadError error={memory.state.error} onRetry={memory.reload} />}
    {memory.state.status === 'ready' && (memory.state.data.length ? <ul className="work-list">
      {memory.state.data.map((entry) => <li key={entry.id} className="work-row work-row--stack">
        <strong>{entry.memoryKey}</strong><p className="work-prose">{entry.content}</p>
        <div className="work-actions">
          <button type="button" className="action-button" onClick={() => setEditing(entry)}>Edit entry</button>
          <button type="button" className="action-button" onClick={() => setRemoving(entry)}>Remove</button>
        </div>
      </li>)}</ul> : <p>No working memory entries.</p>)}
    {editing && <Dialog title={editing === 'new' ? 'Add memory entry' : 'Edit memory entry'} onClose={close}>
      <form className="work-form" onSubmit={(event) => {
        event.preventDefault()
        const fields = new FormData(event.currentTarget)
        const memoryKey = String(fields.get('key')).trim()
        if (!memoryKey || (editing === 'new' && (/[/\\%]/.test(memoryKey) || /^\.{1,2}$/.test(memoryKey)))) {
          action.setMessage('Enter a key without slashes or percent signs.'); return
        }
        void action.run(() => saveAgentMemory(token, companyId, agentId, { memoryKey, content: String(fields.get('content')) }), () => {
          setEditing(undefined)
          memory.reload()
        })
      }}>
        <label>Key<input name="key" defaultValue={editing === 'new' ? '' : editing.memoryKey}
          required maxLength={120} readOnly={editing !== 'new'} /></label>
        <label>Content<textarea name="content" rows={8} maxLength={65536} defaultValue={editing === 'new' ? '' : editing.content} /></label>
        <ActionError message={action.message} />
        <div><button className="primary-button" disabled={action.busy}>Save memory entry</button></div>
      </form>
    </Dialog>}
    {removing && <Dialog title="Remove memory entry" onClose={close}>
      <div className="work-stack"><p>Remove {removing.memoryKey} from working memory?</p>
        <ActionError message={action.message} />
        <div><button type="button" className="primary-button" disabled={action.busy} onClick={() =>
          void action.run(() => deleteAgentMemory(token, companyId, agentId, removing.memoryKey), () => {
            setRemoving(undefined)
            memory.reload()
          })}>Confirm removal</button></div>
      </div>
    </Dialog>}
  </section>
}
