import { useCallback, useEffect, useState } from 'react'
import {
  ApiError, approveAndMerge, createRunPreviewSession, fetchRun, fetchTaskWorkProducts, fetchWorkProductDiff, requestDeliverableChanges,
} from './api'
import { DeliverableEvidence } from './DeliverableEvidence'
import { workProductStatusLabel, workProductStatusTone } from './TaskHelpers'
import type { TaskWorkProduct, WorkProductMerge } from './types'
import { ActionError, Badge, Dialog, LoadError, useAction } from './WorkspaceControls'
import { useResource } from './workspaceData'

type Scope = { token: string; companyId: string; taskId: string }
type ReviewTab = 'Live preview' | 'Changes' | 'Evidence'

export function isManagedRunBranch(product: TaskWorkProduct) {
  return product.provider === 'SHIFTWORK_GIT' && product.productType === 'BRANCH'
    && Boolean(product.runId && product.branchName === `shiftwork/run/${product.runId}`)
}

function BranchChanges({ token, companyId, taskId, productId }: Scope & { productId: string }) {
  const diff = useResource(useCallback((signal) =>
    fetchWorkProductDiff(token, companyId, taskId, productId, signal),
  [token, companyId, taskId, productId]))

  if (diff.state.status === 'loading') return <p role="status">Loading branch changes…</p>
  if (diff.state.status === 'error') return <LoadError error={diff.state.error} onRetry={diff.reload} />

  const { diffStat, patchText, truncated, baseCommitSha, commitSha } = diff.state.data
  return <div className="work-stack">
    <div className="work-heading">
      <h3>Changed files{diffStat?.filesChanged != null && ` (${diffStat.filesChanged})`}</h3>
      {baseCommitSha && commitSha && <code className="work-meta">{baseCommitSha.slice(0, 7)} → {commitSha.slice(0, 7)}</code>}
    </div>
    {Boolean(diffStat?.files?.length) && <ul className="task-diff-file-list review-files">
      {diffStat?.files?.map((file) => <li key={file.path}>
        <code>{file.path}</code>
        <span><span className="task-diff-ins">+{file.insertions ?? 0}</span>{' '}
          <span className="task-diff-del">−{file.deletions ?? 0}</span></span>
      </li>)}
    </ul>}
    {diffStat?.truncated && <p className="work-meta">The file list shows the first {diffStat.files?.length ?? 0} files.</p>}
    {patchText ? <pre className="review-diff" tabIndex={0} aria-label="Unified diff"><code>{patchText}</code></pre>
      : <p className="work-meta">No patch is available for this branch.</p>}
    {truncated && <p className="work-warning">The diff exceeds the server’s display limit.</p>}
  </div>
}

export function LivePreview({ token, companyId, runId }: Pick<Scope, 'token' | 'companyId'> & { runId: string }) {
  const [mobile, setMobile] = useState(() => window.matchMedia('(max-width: 600px)').matches)
  const preview = useResource(useCallback((signal) =>
    createRunPreviewSession(token, companyId, runId, signal), [token, companyId, runId]))
  const session = preview.state.status === 'ready' ? preview.state.data : null
  const [expiredSession, setExpiredSession] = useState<typeof session>(null)
  useEffect(() => {
    if (!session || session.status !== 'READY') return
    const remaining = Date.parse(session.expiresAt) - Date.now()
    if (!Number.isFinite(remaining)) return
    const timer = window.setTimeout(() => setExpiredSession(session), Math.max(0, remaining))
    return () => window.clearTimeout(timer)
  }, [session])
  let source: URL | undefined
  const hasEntry = session?.status === 'READY'
  if (hasEntry) {
    try {
      const url = new URL(session.entryUrl, window.location.origin)
      const local = url.hostname === 'localhost' || url.hostname === '127.0.0.1'
      const prefix = `/api/preview/runs/${encodeURIComponent(runId)}/t/`
      const path = url.pathname.slice(prefix.length)
      if ((url.protocol === 'https:' || (local && url.protocol === 'http:')) && !url.username && !url.password
        && url.pathname.startsWith(prefix) && /^[\w.-]+\/.+/.test(path) && !url.search && !url.hash) source = url
    } catch {
      // Keep the frame empty if the preview API returns an invalid capability URL.
    }
  }

  return <div className="work-stack">
    <div className="work-heading">
      <div className="work-actions" role="group" aria-label="Preview viewport">
        <button type="button" className="action-button" aria-pressed={!mobile} onClick={() => setMobile(false)}>Desktop</button>
        <button type="button" className="action-button" aria-pressed={mobile} onClick={() => setMobile(true)}>Mobile</button>
      </div>
      <button type="button" className="action-button" onClick={preview.reload}>Reload preview</button>
    </div>
    {preview.state.status === 'loading' && <p role="status">Loading preview…</p>}
    {preview.state.status === 'error' && <p className="work-warning" role="alert">The preview could not be opened. Reload it to try again.</p>}
    {session && (session === expiredSession
      ? <p className="work-warning" role="status">The preview session expired. Reload preview to continue.</p>
      : source
      ? <div className="review-preview" tabIndex={0} aria-label={mobile ? 'Mobile preview area' : 'Desktop preview area'}>
        <iframe className={mobile ? 'review-preview-mobile' : undefined} title="Live deliverable preview"
          src={source.href} sandbox="allow-scripts" referrerPolicy="no-referrer" />
      </div>
      : hasEntry ? <p className="work-warning" role="alert">The preview URL is invalid.</p>
        : <p className="work-meta">No published HTML entry was found for this run.</p>)}
  </div>
}

export function DeliverableReview({
  token, companyId, taskId, product: initialProduct, onChanged,
}: Scope & {
  product: TaskWorkProduct
  onChanged: () => void
}) {
  const [tab, setTab] = useState<ReviewTab>('Changes')
  const [updatedProduct, setUpdatedProduct] = useState<TaskWorkProduct>()
  const [mergeResult, setMergeResult] = useState<WorkProductMerge>()
  const [confirm, setConfirm] = useState<'merge' | 'changes'>()
  const [note, setNote] = useState('')
  const action = useAction()
  const product = updatedProduct ?? initialProduct
  const runId = product.runId
  const reviewable = product.status === 'APPROVED' || product.status === 'READY_FOR_REVIEW'
  const canMerge = reviewable && Boolean(runId && product.commitSha)
  const canRequestChanges = reviewable && Boolean(runId)
  const savedBranch = product.metadata?.mergedIntoBranch
  const savedCommit = product.metadata?.mergeCommitSha
  const mergedBranch = mergeResult?.targetBranch ?? (typeof savedBranch === 'string' ? savedBranch : undefined)
  const mergedCommit = mergeResult?.mergeCommitSha ?? (typeof savedCommit === 'string' ? savedCommit : undefined)

  return <section className="work-stack deliverable-review" aria-label="Deliverable review">
    <div className="work-heading">
      <code className="work-meta">{product.branchName}</code>
      <Badge value={workProductStatusLabel(product.status)} tone={workProductStatusTone(product.status)} />
    </div>
    <div className="work-actions review-tabs" role="group" aria-label="Deliverable review views">
      {(['Live preview', 'Changes', 'Evidence'] as const).map((view) =>
        <button key={view} className="action-button" type="button" aria-pressed={tab === view} onClick={() => setTab(view)}>{view}</button>)}
    </div>
    {tab === 'Live preview' && runId && <LivePreview token={token} companyId={companyId} runId={runId} />}
    {tab === 'Changes' && <BranchChanges token={token} companyId={companyId} taskId={taskId} productId={product.id} />}
    {tab === 'Evidence' && product.runId && <DeliverableEvidence token={token} companyId={companyId} runId={product.runId} />}
    <footer className="work-stack review-footer">
      {product.status === 'MERGED' && <p role="status">
        {mergedBranch ? <>Merged into <code>{mergedBranch}</code>
          {mergedCommit && <> as <code>{mergedCommit.slice(0, 12)}</code></>}.</> : 'Branch merged.'}
      </p>}
      {product.status === 'CHANGES_REQUESTED' && <p role="status">Changes requested. This branch is available for revision.</p>}
      {reviewable && !canMerge && <p className="work-meta">A recorded branch commit is required to approve and merge.</p>}
      {!confirm && (canMerge || canRequestChanges) && <div className="work-actions">
        {canMerge && <button type="button" className="primary-button" onClick={() => setConfirm('merge')}>Approve &amp; Merge</button>}
        {canRequestChanges && <button type="button" className="action-button" onClick={() => setConfirm('changes')}>Request changes</button>}
      </div>}
      {confirm === 'merge' && canMerge && runId && product.commitSha && <div className="work-stack">
        <p>Approve commit <code>{product.commitSha.slice(0, 12)}</code> and merge it into the company’s default branch?</p>
        <div className="work-actions">
          <button type="button" className="primary-button" disabled={action.busy} onClick={() => {
            void action.run(async () => {
              const run = await fetchRun(token, companyId, runId)
              if (run.taskId !== taskId || !run.taskContractVersion || !product.commitSha) {
                throw new ApiError(409, 'This run is missing the contract or commit needed for approval.')
              }
              try {
                return await approveAndMerge(token, companyId, taskId, {
                  workProductId: product.id, expectedHeadCommitSha: product.commitSha,
                  expectedContractVersion: run.taskContractVersion,
                })
              } catch (error) {
                if (error instanceof ApiError) {
                  switch (error.data?.code) {
                    case 'MERGE_CONFLICT':
                      throw new ApiError(409, 'Merge conflict. The branch is still available for revision.')
                    case 'STALE_HEAD':
                    case 'STALE_CONTRACT':
                      throw new ApiError(409, 'The branch or task contract changed. Reopen the review to inspect the latest version.')
                    case 'ALREADY_MERGED':
                      throw new ApiError(409, 'This branch was already merged. Reopen the review for the latest status.')
                  }
                }
                throw new ApiError(0, 'Could not merge the branch. Reload the task to check its status before retrying.')
              }
            }, ({ merge: result }) => {
              setMergeResult(result)
              setUpdatedProduct(result.workProduct)
              setConfirm(undefined)
              onChanged()
            })
          }}>{action.busy ? 'Merging…' : 'Confirm merge'}</button>
          <button type="button" className="action-button" disabled={action.busy} onClick={() => {
            action.setMessage('')
            setConfirm(undefined)
          }}>Cancel</button>
        </div>
      </div>}
      {confirm === 'changes' && canRequestChanges && runId && <form className="work-form work-stack" onSubmit={(event) => {
        event.preventDefault()
        if (!note.trim()) return
        void action.run(() => requestDeliverableChanges(token, companyId, taskId, {
          note: note.trim(), runId, workProductId: product.id,
        }), () => {
          setUpdatedProduct({ ...product, status: 'CHANGES_REQUESTED' })
          setConfirm(undefined)
          onChanged()
        }, 'Could not request changes. Reload the task to check its review status before retrying.')
      }}>
        <label>What needs to change?<textarea value={note} onChange={(event) => setNote(event.target.value)} required maxLength={8000} rows={3} /></label>
        <div className="work-actions">
          <button type="submit" className="primary-button" disabled={action.busy || !note.trim()}>{action.busy ? 'Sending…' : 'Send change request'}</button>
          <button type="button" className="action-button" disabled={action.busy} onClick={() => {
            action.setMessage('')
            setConfirm(undefined)
          }}>Cancel</button>
        </div>
      </form>}
      <ActionError message={action.message} />
    </footer>
  </section>
}

export function RunDeliverableReview({ token, companyId, taskId, runId, onClose, onChanged }: Scope & {
  runId: string
  onClose: () => void
  onChanged: () => void
}) {
  const branch = useResource(useCallback(async (signal) => {
    const products = await fetchTaskWorkProducts(token, companyId, taskId, signal)
    return products.find((product) => product.runId === runId && isManagedRunBranch(product))
  }, [token, companyId, taskId, runId]))

  return <Dialog title="Review deliverable" className="deliverable-dialog" onClose={onClose}>
    {branch.state.status === 'loading' && <p role="status">Loading deliverable…</p>}
    {branch.state.status === 'error' && <LoadError error={branch.state.error} onRetry={branch.reload} />}
    {branch.state.status === 'ready' && (branch.state.data
      ? <DeliverableReview token={token} companyId={companyId} taskId={taskId} product={branch.state.data} onChanged={onChanged} />
      : <div className="work-actions"><p className="work-meta">No managed branch is available for this run.</p>
        <button type="button" className="action-button" onClick={branch.reload}>Refresh deliverable</button></div>)}
  </Dialog>
}
