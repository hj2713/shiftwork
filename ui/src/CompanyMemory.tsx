import { useCallback, useId, useState } from 'react'
import {
  ApiError, deleteCompanyMemory, deleteLearnedSkill, fetchCompanyMemory, fetchDreamingRuns, fetchLearnedSkills,
  pinCompanyMemory, saveCompanyMemory, saveLearnedSkill, updateLearnedSkillStatus,
} from './api'
import type { LearnedSkill, MemoryInput, MemoryRecord, MemoryTier, SkillInput } from './phase5Types'
import { ActionError, Badge, codeDate, Dialog, labelFor, LoadError, useAction } from './WorkspaceControls'
import { useResource } from './workspaceData'

type Scope = { token: string; companyId: string }
const views = { CORE: 'Core memory', EPISODIC: 'Episodes', ARCHIVAL: 'Long-term memory', skills: 'Learned playbooks', dreaming: 'Dreaming' } as const
type View = keyof typeof views

export function CompanyMemory(props: Scope) {
  const [view, setView] = useState<View>('CORE')
  return <section className="work-page work-stack">
    <h1>Company Memory &amp; Skills</h1>
    <nav className="work-actions" aria-label="Company memory views">
      {(Object.keys(views) as View[]).map((value) => <button className="action-button" type="button"
        key={value} aria-pressed={view === value} onClick={() => setView(value)}>{views[value]}</button>)}
    </nav>
    {view === 'skills' ? <Playbooks {...props} /> : view === 'dreaming' ? <Dreaming {...props} />
      : <MemoryRecords key={view} {...props} tier={view} />}
  </section>
}

function memoryInput(record: MemoryRecord): MemoryInput {
  const { agentId, taskId, tier, scope, memoryKey, title, content, tags, importance, confidence, pinned, sourceRunId, sourceCommitSha } = record
  return { agentId, taskId, tier, scope, memoryKey, title, content, tags, importance, confidence, pinned, sourceRunId, sourceCommitSha }
}

function MemoryRecords({ token, companyId, tier }: Scope & { tier: MemoryTier }) {
  const [includeArchived, setIncludeArchived] = useState(false)
  const records = useResource(useCallback((signal) => fetchCompanyMemory(token, companyId, tier, includeArchived, signal),
    [token, companyId, tier, includeArchived]))
  const [editing, setEditing] = useState<MemoryRecord>()
  const [removing, setRemoving] = useState<MemoryRecord>()
  const action = useAction()

  return <section className="work-panel work-stack">
    <div className="work-heading">
      <h2>{views[tier]}</h2>
      <label className="work-check phase5-check"><input type="checkbox" checked={includeArchived}
        onChange={(event) => setIncludeArchived(event.target.checked)} />Include archived records</label>
    </div>
    {records.state.status === 'loading' && <p role="status">Loading memory…</p>}
    {records.state.status === 'error' && <LoadError error={records.state.error} onRetry={records.reload} />}
    {records.state.status === 'ready' && (records.state.data.length === 0 ? <p>No records in this tier yet.</p> :
      <ul className="work-list">{records.state.data.map((record) => <li className="work-row work-row--stack" key={record.id}>
        <details className="work-details">
          <summary className="phase5-text">{record.title || record.memoryKey}</summary>
          <pre className="work-prose phase5-content">{record.content}</pre>
          {record.tags.length > 0 && <p className="work-meta phase5-text">{record.tags.join(' · ')}</p>}
        </details>
        <div className="work-actions">
          <Badge value={labelFor(record.scope)} />
          {record.pinned && <Badge value="Pinned" />}
          {record.archivedAt && <Badge value={record.supersededById ? 'Superseded' : 'Archived'} />}
          <span className="work-meta">{record.byteSize.toLocaleString()} bytes · {codeDate(record.updatedAt)}</span>
        </div>
        {tier === 'CORE' && !record.archivedAt && <div className="work-actions" aria-label={`Actions for ${record.title || record.memoryKey}`}>
          <button type="button" className="action-button" disabled={action.busy} onClick={() =>
            void action.run(() => pinCompanyMemory(token, companyId, record.id, !record.pinned), records.reload, 'Could not update the pin. Try again.')
          }>{record.pinned ? 'Unpin memory' : 'Pin memory'}</button>
          <button type="button" className="action-button" onClick={() => setEditing(record)}>Edit memory</button>
          <button type="button" className="action-button" onClick={() => setRemoving(record)}>Delete memory</button>
        </div>}
      </li>)}</ul>)}
    <ActionError message={action.message} />
    {editing && <MemoryEditor record={editing} token={token} companyId={companyId}
      onClose={() => setEditing(undefined)} onSaved={() => { setEditing(undefined); records.reload() }} />}
    {removing && <MemoryDelete record={removing} token={token} companyId={companyId}
      onClose={() => setRemoving(undefined)} onSaved={() => { setRemoving(undefined); records.reload() }} />}
  </section>
}

function MemoryEditor({ token, companyId, record, onClose, onSaved }: Scope & {
  record: MemoryRecord; onClose: () => void; onSaved: () => void
}) {
  const action = useAction()
  const contentId = useId()
  const [content, setContent] = useState(record.content)
  const bytes = new TextEncoder().encode(content.trim()).length
  return <Dialog title="Edit core memory" onClose={onClose}>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const data = new FormData(event.currentTarget)
      if (!bytes || bytes > 4096) return
      const title = String(data.get('title')).trim()
      if (!title) { action.setMessage('Enter a memory title.'); return }
      void action.run(async () => {
        try {
          return await saveCompanyMemory(token, companyId, { ...memoryInput(record), title, content })
        } catch (error) {
          const message = error instanceof ApiError && error.data?.code === 'CORE_MEMORY_BUDGET_EXCEEDED'
            ? 'This edit exceeds the 4,096-byte core memory budget. Shorten this record or remove another entry.'
            : 'Could not save the memory. Try again.'
          throw new ApiError(0, message)
        }
      }, onSaved)
    }}>
      <label>Title<input name="title" defaultValue={record.title} required /></label>
      <label htmlFor={contentId}>Memory</label>
      <textarea id={contentId} name="content" rows={8} required value={content} onChange={(event) => setContent(event.target.value)}
        aria-describedby="core-memory-size" />
      <p className="work-meta" id="core-memory-size">{bytes.toLocaleString()} bytes · 4,096-byte core memory budget</p>
      <ActionError message={action.message} />
      <div><button className="primary-button" disabled={action.busy || !bytes || bytes > 4096}>Save memory</button></div>
    </form>
  </Dialog>
}

function MemoryDelete({ token, companyId, record, onClose, onSaved }: Scope & {
  record: MemoryRecord; onClose: () => void; onSaved: () => void
}) {
  const action = useAction()
  return <Dialog title="Delete core memory?" onClose={onClose}>
    <div className="work-stack">
      <p className="phase5-text">Permanently delete “{record.title || record.memoryKey}” from company memory.</p>
      <ActionError message={action.message} />
      <div><button type="button" className="action-button" disabled={action.busy}
        onClick={() => void action.run(() => deleteCompanyMemory(token, companyId, record.id), onSaved, 'Could not delete the memory. Try again.')}>Delete permanently</button></div>
    </div>
  </Dialog>
}

function Playbooks({ token, companyId }: Scope) {
  const skills = useResource(useCallback((signal) => fetchLearnedSkills(token, companyId, signal), [token, companyId]))
  const [editing, setEditing] = useState<LearnedSkill>()
  const [removing, setRemoving] = useState<LearnedSkill>()
  const action = useAction()
  return <section className="work-panel work-stack">
    <h2>Learned playbooks</h2>
    {skills.state.status === 'loading' && <p role="status">Loading playbooks…</p>}
    {skills.state.status === 'error' && <LoadError error={skills.state.error} onRetry={skills.reload} />}
    {skills.state.status === 'ready' && (skills.state.data.length === 0 ? <p>No learned playbooks yet.</p> :
      <ul className="work-list">{skills.state.data.map((skill) => <li className="work-row work-row--stack" key={skill.id}>
        <details className="work-details">
          <summary className="phase5-text">{skill.title || skill.slug}</summary>
          {skill.summary && <p className="work-prose">{skill.summary}</p>}
          <pre className="work-prose phase5-content">{skill.skillMarkdown}</pre>
        </details>
        <div className="work-actions">
          <Badge value={labelFor(skill.status)} />
          <span className="work-meta">Used {skill.usageCount.toLocaleString()} times</span>
          <button type="button" className="action-button" onClick={() => setEditing(skill)}>Edit playbook</button>
          <button type="button" className="action-button" disabled={action.busy} onClick={() => void action.run(
            () => updateLearnedSkillStatus(token, companyId, skill.id, skill.status === 'ACTIVE' ? 'ARCHIVED' : 'ACTIVE'),
            skills.reload, 'Could not update the playbook status. Try again.',
          )}>{skill.status === 'ACTIVE' ? 'Archive playbook' : 'Activate playbook'}</button>
          <button type="button" className="action-button" onClick={() => { action.setMessage(''); setRemoving(skill) }}>Delete playbook</button>
        </div>
      </li>)}</ul>)}
    {!removing && <ActionError message={action.message} />}
    {removing && <Dialog title="Delete learned playbook?" onClose={() => setRemoving(undefined)}>
      <div className="work-stack">
        <p className="phase5-text">Delete “{removing.title || removing.slug}” from learned playbooks. Future runs will stop recalling it.</p>
        <ActionError message={action.message} />
        <div><button type="button" className="action-button" disabled={action.busy} onClick={() => void action.run(
          () => deleteLearnedSkill(token, companyId, removing.id),
          () => { setRemoving(undefined); skills.reload() }, 'Could not delete the playbook. Try again.',
        )}>Delete permanently</button></div>
      </div>
    </Dialog>}
    {editing && <PlaybookEditor token={token} companyId={companyId} skill={editing}
      onClose={() => setEditing(undefined)} onSaved={() => { setEditing(undefined); skills.reload() }} />}
  </section>
}

function PlaybookEditor({ token, companyId, skill, onClose, onSaved }: Scope & {
  skill: LearnedSkill; onClose: () => void; onSaved: () => void
}) {
  const action = useAction()
  const markdownId = useId()
  const { agentId, slug, confidence, triggerKeywords, verifiedRunId, status } = skill
  return <Dialog title="Edit learned playbook" onClose={onClose}>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const data = new FormData(event.currentTarget)
      const input: SkillInput = {
        agentId, slug, confidence, triggerKeywords, verifiedRunId, status,
        title: String(data.get('title')).trim(), summary: String(data.get('summary')).trim() || null,
        skillMarkdown: String(data.get('playbook')),
      }
      if (!input.title || !input.skillMarkdown.trim()) { action.setMessage('Enter a title and playbook content.'); return }
      void action.run(() => saveLearnedSkill(token, companyId, input), onSaved, 'Could not save the playbook. Try again.')
    }}>
      <label>Title<input name="title" defaultValue={skill.title} required /></label>
      <label>Summary<input name="summary" defaultValue={skill.summary ?? ''} /></label>
      <label htmlFor={markdownId}>SKILL.md</label>
      <textarea id={markdownId} name="playbook" rows={10} defaultValue={skill.skillMarkdown} required />
      {status === 'ACTIVE' && <p className="work-meta">Saving updates the active SKILL.md in the company workspace.</p>}
      <ActionError message={action.message} />
      <div><button className="primary-button" disabled={action.busy}>Save playbook</button></div>
    </form>
  </Dialog>
}

function Dreaming({ token, companyId }: Scope) {
  const runs = useResource(useCallback((signal) => fetchDreamingRuns(token, companyId, signal), [token, companyId]))
  return <section className="work-panel work-stack">
    <div className="work-heading"><h2>Dreaming history</h2>
      <button type="button" className="action-button" onClick={runs.reload}>Refresh history</button></div>
    {runs.state.status === 'loading' && <p role="status">Loading Dreaming history…</p>}
    {runs.state.status === 'error' && <LoadError error={runs.state.error} onRetry={runs.reload} />}
    {runs.state.status === 'ready' && (runs.state.data.length === 0 ? <p>No consolidation runs yet.</p> :
      <ul className="work-list">{runs.state.data.map((run) => <li className="work-row work-row--stack" key={run.id}>
        <h3>{codeDate(run.createdAt)}</h3>
        <p className="work-prose">{run.summary}</p>
        <dl className="work-definition">
          <div><dt>Trigger</dt><dd>{labelFor(run.triggerKind)}</dd></div>
          <div><dt>Memories reviewed</dt><dd>{run.memoriesScanned}</dd></div>
          <div><dt>Duplicates merged</dt><dd>{run.duplicatesMerged}</dd></div>
          <div><dt>Memories archived</dt><dd>{run.memoriesArchived}</dd></div>
          <div><dt>Playbooks proposed</dt><dd>{run.skillsProposed}</dd></div>
        </dl>
        {run.docProposals.length > 0 && <details className="work-details">
          <summary>Proposed documentation updates</summary>
          <ul>{run.docProposals.map((proposal, index) => <li className="work-prose" key={index}>{proposal}</li>)}</ul>
        </details>}
      </li>)}</ul>)}
  </section>
}
