import { useCallback, useState } from 'react'
import { createDoc, fetchDoc, fetchDocs, fetchDocRevisions, restoreDocRevision, updateDoc } from './api'
import { agentPath, companyPath, navigateTo } from './router'
import type { CompanyDocument, DocumentRevision } from './types'
import { ActionError, Badge, codeDate, Dialog, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { useResource } from './workspaceData'

export function DocsWorkspace({ token, companyId, docId }: { token: string; companyId: string; docId?: string }) {
  return docId ? <DocDetail key={docId} token={token} companyId={companyId} docId={docId} />
    : <DocsList token={token} companyId={companyId} />
}

function DocsList({ token, companyId }: { token: string; companyId: string }) {
  const docs = useResource(useCallback((signal) => fetchDocs(token, companyId, signal), [token, companyId]))
  const [creating, setCreating] = useState(false)
  const path = companyPath(companyId, 'docs')

  return <section className="work-page">
    <header className="work-heading"><h1>Docs</h1>
      <button type="button" className="primary-button" onClick={() => setCreating(true)}>New document</button></header>
    {docs.state.status === 'loading' && <p role="status">Loading documents…</p>}
    {docs.state.status === 'error' && <LoadError error={docs.state.error} onRetry={docs.reload} />}
    {docs.state.status === 'ready' && (docs.state.data.length ? <ul className="work-list">
      {docs.state.data.map((doc) => <li key={doc.id} className="work-row">
        <div><WorkspaceLink className="work-row-link" href={`${path}/${encodeURIComponent(doc.id)}`}>{doc.title}</WorkspaceLink>
          <p className="work-meta">Updated {codeDate(doc.updatedAt)}</p></div>
        <Badge value={`Version ${doc.version}`} />
      </li>)}
    </ul> : <p className="work-panel">No company documents yet.</p>)}
    {creating && <Dialog title="New document" onClose={() => setCreating(false)}>
      <DocForm token={token} companyId={companyId} onSaved={(doc) => navigateTo(`${path}/${encodeURIComponent(doc.id)}`)} />
    </Dialog>}
  </section>
}

function DocDetail({ token, companyId, docId }: { token: string; companyId: string; docId: string }) {
  const doc = useResource(useCallback((signal) => fetchDoc(token, companyId, docId, signal), [token, companyId, docId]))
  const [editing, setEditing] = useState(false)
  const [history, setHistory] = useState(false)
  const current = doc.state.status === 'ready' ? doc.state.data : null
  return <section className="work-page">
    <WorkspaceLink className="work-back" href={companyPath(companyId, 'docs')}>Back to Docs</WorkspaceLink>
    {doc.state.status === 'loading' && <p role="status">Loading document…</p>}
    {doc.state.status === 'error' && <LoadError error={doc.state.error} onRetry={doc.reload} />}
    {current && <>
      <header className="work-heading"><h1>{current.title}</h1>
        <div className="work-actions">
          <button type="button" className="action-button" onClick={() => setHistory(true)}>View history</button>
          <button type="button" className="action-button" onClick={() => setEditing(true)}>Edit document</button>
        </div></header>
      <div className="work-panel work-stack">
        <p className="work-meta">Version {current.version} · Updated {codeDate(current.updatedAt)}</p>
        <DocumentAuthor companyId={companyId} entry={current} />
        <p className="work-prose">{current.content || 'This document is empty.'}</p>
      </div>
      {history && <DocumentHistory token={token} document={current} onClose={() => setHistory(false)}
        onRestored={(updated) => { doc.setData(updated); setHistory(false) }} />}
      {editing && <Dialog title="Edit document" onClose={() => setEditing(false)}>
        <DocForm token={token} companyId={companyId} document={current} onSaved={(saved) => {
          doc.setData(saved)
          setEditing(false)
        }} />
      </Dialog>}
    </>}
  </section>
}

function DocumentAuthor({ companyId, entry }: { companyId: string; entry: Pick<CompanyDocument, 'authorLabel' | 'authorAgentId' | 'sourceRunId'> }) {
  const { authorLabel, authorAgentId, sourceRunId } = entry
  if (!authorLabel && !authorAgentId) return null
  return <p className="work-meta">{authorAgentId ? 'Agent' : 'Person'} · {authorLabel ?? 'Author'}
    {authorAgentId && sourceRunId && <> · <WorkspaceLink href={`${agentPath(companyId, authorAgentId, 'runs')}?${new URLSearchParams({ run: sourceRunId })}`}>View source run</WorkspaceLink></>}
  </p>
}

function DocForm({ token, companyId, document, onSaved }: {
  token: string; companyId: string; document?: CompanyDocument; onSaved: (doc: CompanyDocument) => void
}) {
  const action = useAction()
  return <form className="work-form" onSubmit={(event) => {
    event.preventDefault()
    const data = new FormData(event.currentTarget)
    const input = { title: String(data.get('title')).trim(), content: String(data.get('content')) }
    if (!input.title) { action.setMessage('Enter a document title.'); return }
    void action.run(() => document ? updateDoc(token, companyId, document.id, input) : createDoc(token, companyId, input), onSaved)
  }}>
    <label>Title<input name="title" required maxLength={200} defaultValue={document?.title} /></label>
    <label>Content<textarea name="content" rows={12} maxLength={262144} defaultValue={document?.content} /></label>
    <ActionError message={action.message} />
    <div><button className="primary-button" disabled={action.busy}>{document ? 'Save document' : 'Create document'}</button></div>
  </form>
}

function DocumentHistory({ token, document, onClose, onRestored }: {
  token: string; document: CompanyDocument; onClose: () => void; onRestored: (doc: CompanyDocument) => void
}) {
  const { companyId, id } = document
  const history = useResource(useCallback((signal) => fetchDocRevisions(token, companyId, id, signal), [token, companyId, id]))
  const [selected, setSelected] = useState<DocumentRevision>()
  const [confirm, setConfirm] = useState(false)
  const action = useAction()

  return <Dialog title="Document history" onClose={() => { if (!action.busy) onClose() }}>
    <div className="work-stack">
      {history.state.status === 'loading' && <p role="status">Loading revisions…</p>}
      {history.state.status === 'error' && <LoadError error={history.state.error} onRetry={history.reload} />}
      {history.state.status === 'ready' && (history.state.data.length ? <ul className="work-list">
        {[...history.state.data].sort((a, b) => b.version - a.version).map((revision) => <li key={revision.id} className="work-row">
          <div><strong>Version {revision.version}</strong>
            <p className="work-meta">{codeDate(revision.createdAt)}</p>
            <DocumentAuthor companyId={companyId} entry={revision} /></div>
          <button className="action-button" type="button" disabled={action.busy} onClick={() => {
            setSelected(revision); setConfirm(false); action.setMessage('')
          }}>Compare version {revision.version}</button>
        </li>)}
      </ul> : <p>No versions are available.</p>)}
      {selected && <div className="work-stack">
        <div className="work-fields">
          <section className="work-panel work-stack"><h3>Version {selected.version}</h3><strong>{selected.title}</strong><pre className="work-prose">{selected.content}</pre></section>
          <section className="work-panel work-stack"><h3>Current version {document.version}</h3><strong>{document.title}</strong><pre className="work-prose">{document.content}</pre></section>
        </div>
        {selected.version !== document.version && (confirm ? <div className="work-stack">
          <p>Restore version {selected.version} as a new current version?</p>
          <div className="work-actions">
            <button type="button" className="primary-button" disabled={action.busy} onClick={() =>
              void action.run(() => restoreDocRevision(token, companyId, id, selected.id), onRestored)}>Confirm restore</button>
            <button type="button" className="action-button" disabled={action.busy} onClick={() => setConfirm(false)}>Cancel</button>
          </div>
        </div> : <div><button type="button" className="action-button" onClick={() => setConfirm(true)}>Restore this version</button></div>)}
        <ActionError message={action.message} />
      </div>}
    </div>
  </Dialog>
}
