import { useId, useState } from 'react'
import { createTaskWorkProduct, updateTaskWorkProduct } from './api'
import { DeliverableReview, isManagedRunBranch } from './DeliverableReview'
import { workProductStatusLabel, workProductStatusTone, workProductTypeLabel } from './TaskHelpers'
import type { TaskDetail, TaskWorkProduct, TaskWorkProductProvider, TaskWorkProductType } from './types'
import { ActionError, Badge, codeDate, Dialog, LoadError, useAction } from './WorkspaceControls'

const attachableTypes: Array<{ value: TaskWorkProductType; label: string }> = [
  { value: 'PULL_REQUEST', label: 'Pull request' },
  { value: 'PREVIEW_URL', label: 'Live preview' },
  { value: 'BRANCH', label: 'Git branch' },
  { value: 'DOCUMENT', label: 'Document' },
  { value: 'ARTIFACT', label: 'Artifact' },
]

function sanitizeWorkProductUrl(url?: string | null): string | null {
  if (!url) return null
  const trimmed = url.trim()
  if (!trimmed) return null
  if (/^https?:\/\//i.test(trimmed) || /^\/(?![/\\])/.test(trimmed)) return trimmed
  return null
}

function defaultProviderForType(type: TaskWorkProductType): TaskWorkProductProvider {
  switch (type) {
    case 'PULL_REQUEST': return 'GITHUB'
    case 'PREVIEW_URL':
    case 'RUNTIME_SERVICE': return 'LOCAL_PREVIEW'
    case 'BRANCH':
    case 'COMMIT': return 'SHIFTWORK_GIT'
    case 'DOCUMENT': return 'SHIFTWORK_DOC'
    case 'ARTIFACT':
    default: return 'CUSTOM'
  }
}

export function TaskWorkProductsPanel({
  token,
  companyId,
  task,
  products,
  loading,
  error,
  unavailable = false,
  onChanged,
  onRetry,
  onOpenRun,
}: {
  token: string
  companyId: string
  task: TaskDetail
  products: TaskWorkProduct[]
  loading: boolean
  error: unknown
  unavailable?: boolean
  onChanged: () => void
  onRetry: () => void
  onOpenRun?: (runId: string) => void
}) {
  const headingId = useId()
  const action = useAction()
  const [adding, setAdding] = useState(false)
  const [productType, setProductType] = useState<TaskWorkProductType>('PULL_REQUEST')
  const [title, setTitle] = useState('')
  const [url, setUrl] = useState('')
  const [branchName, setBranchName] = useState('')
  const [isPrimary, setIsPrimary] = useState(false)
  const [reviewProductId, setReviewProductId] = useState<string>()
  const reviewProduct = products.find((product) => product.id === reviewProductId && isManagedRunBranch(product))

  const sortedProducts = [...products].sort((a, b) => {
    if (a.isPrimary !== b.isPrimary) return a.isPrimary ? -1 : 1
    return Date.parse(b.createdAt) - Date.parse(a.createdAt)
  })

  function resetAttachForm() {
    setProductType('PULL_REQUEST')
    setTitle('')
    setUrl('')
    setBranchName('')
    setIsPrimary(false)
    action.setMessage('')
  }

  function handleAttach(event: React.FormEvent) {
    event.preventDefault()
    const trimmedTitle = title.trim()
    if (!trimmedTitle) {
      action.setMessage('Enter a title for this deliverable or link.')
      return
    }
    const trimmedUrl = url.trim()
    const safeUrl = trimmedUrl ? sanitizeWorkProductUrl(trimmedUrl) : null
    if (trimmedUrl && !safeUrl) {
      action.setMessage('Enter an http(s) URL or relative path starting with /.')
      return
    }

    void action.run(async () => {
      await createTaskWorkProduct(token, companyId, task.id, {
        productType,
        provider: defaultProviderForType(productType),
        title: trimmedTitle,
        url: safeUrl,
        branchName: branchName.trim() || null,
        isPrimary,
      })
      resetAttachForm()
      setAdding(false)
      onChanged()
    })
  }

  function handleSetPrimary(item: TaskWorkProduct) {
    void action.run(async () => {
      await updateTaskWorkProduct(token, companyId, task.id, item.id, { isPrimary: true })
      onChanged()
    })
  }

  return (
    <section className="work-panel work-stack task-work-products" aria-labelledby={headingId}>
      <div className="work-heading">
        <div>
          <h2 id={headingId}>Deliverables &amp; code</h2>
          <p className="work-meta">Branches, commits, live previews, docs, and pull requests across runs.</p>
        </div>
        {!unavailable && (
          <button
            type="button"
            className="action-button"
            aria-expanded={adding}
            onClick={() => {
              if (adding) {
                resetAttachForm()
                setAdding(false)
              } else {
                action.setMessage('')
                setAdding(true)
              }
            }}
          >
            {adding ? 'Close form' : '+ Attach PR / link'}
          </button>
        )}
      </div>

      {adding && (
        <form className="work-form task-work-product-form" onSubmit={handleAttach}>
          <div className="work-fields">
            <label>
              Type
              <select value={productType} onChange={(event) => setProductType(event.target.value as TaskWorkProductType)}>
                {attachableTypes.map((opt) => (
                  <option key={opt.value} value={opt.value}>{opt.label}</option>
                ))}
              </select>
            </label>
            <label>
              Title
              <input
                value={title}
                required
                placeholder="e.g. Fix checkout race (#42)"
                onChange={(event) => setTitle(event.target.value)}
              />
            </label>
          </div>
          <div className="work-fields">
            <label>
              Link URL <span className="work-meta">(optional)</span>
              <input
                type="text"
                inputMode="url"
                value={url}
                autoCorrect="off"
                autoCapitalize="none"
                spellCheck={false}
                placeholder="https://github.com/org/repo/pull/42"
                onChange={(event) => setUrl(event.target.value)}
              />
            </label>
            <label>
              Branch name <span className="work-meta">(optional)</span>
              <input
                value={branchName}
                autoCorrect="off"
                autoCapitalize="none"
                spellCheck={false}
                placeholder="sw-12-fix-race"
                onChange={(event) => setBranchName(event.target.value)}
              />
            </label>
          </div>
          <label className="work-check">
            <input type="checkbox" checked={isPrimary} onChange={(event) => setIsPrimary(event.target.checked)} />
            Mark as primary deliverable
          </label>
          <ActionError message={action.message} />
          <div className="work-actions">
            <button type="submit" className="primary-button" disabled={action.busy}>
              {action.busy ? 'Saving…' : 'Attach deliverable'}
            </button>
          </div>
        </form>
      )}

      {loading && <p role="status">Loading deliverables and code links…</p>}
      {error ? <LoadError error={error} onRetry={onRetry} /> : null}

      {!loading && !error && (
        sortedProducts.length === 0 ? (
          <p className="work-meta">
            No branches, commits, previews, or pull requests attached yet. Git worktrees created by agent runs appear here automatically.
          </p>
        ) : (
          <ul className="task-work-product-list">
            {sortedProducts.map((item) => {
              const diff = item.diffStat ?? item.diffStatJson ?? null
              const hasDiffCounts = diff && (diff.filesChanged !== undefined || diff.insertions !== undefined || diff.deletions !== undefined)
              return (
                <li
                  key={item.id}
                  className={`task-work-product-item${item.isPrimary ? ' is-primary' : ''}`}
                >
                  <div className="work-heading">
                    <div className="task-work-product-item__title">
                      <Badge value={workProductTypeLabel(item.productType)} />
                      {item.isPrimary && <Badge value="Primary" tone="success" />}
                      <Badge value={workProductStatusLabel(item.status)} tone={workProductStatusTone(item.status)} />
                      <strong>{item.title}</strong>
                    </div>
                    <time className="work-meta" dateTime={item.createdAt}>{codeDate(item.createdAt)}</time>
                  </div>

                  <div className="task-work-product-item__meta work-meta">
                    {item.branchName && (
                      <span>
                        Branch <code>{item.branchName}</code>
                      </span>
                    )}
                    {item.commitSha && (
                      <span>
                        Commit <code title={item.commitSha}>{item.commitSha.slice(0, 7)}</code>
                      </span>
                    )}
                    {hasDiffCounts && (
                      <span className="task-diff-counts">
                        {diff.filesChanged !== undefined && `${diff.filesChanged} file${diff.filesChanged === 1 ? '' : 's'}`}
                        {diff.insertions !== undefined && <span className="task-diff-ins"> +{diff.insertions}</span>}
                        {diff.deletions !== undefined && <span className="task-diff-del"> -{diff.deletions}</span>}
                      </span>
                    )}
                  </div>

                  {diff?.files && diff.files.length > 0 && (
                    <details className="work-details">
                      <summary>
                        Changed files ({diff.files.length}{diff.truncated ? ', truncated' : ''})
                      </summary>
                      <ul className="task-diff-file-list">
                        {diff.files.map((file) => (
                          <li key={file.path} className="work-meta">
                            <code>{file.path}</code>
                            {(file.insertions !== undefined || file.deletions !== undefined) && (
                              <span>
                                {file.insertions !== undefined && <span className="task-diff-ins"> +{file.insertions}</span>}
                                {file.deletions !== undefined && <span className="task-diff-del"> -{file.deletions}</span>}
                              </span>
                            )}
                          </li>
                        ))}
                      </ul>
                    </details>
                  )}

                  <div className="work-actions">
                    {isManagedRunBranch(item) && (
                      <button type="button" className="action-button" onClick={() => setReviewProductId(item.id)}>
                        Review deliverable
                      </button>
                    )}
                    {(() => {
                      const safeHref = sanitizeWorkProductUrl(item.url)
                      if (!safeHref) return null
                      const isRelative = /^\/(?![/\\])/.test(safeHref)
                      return (
                        <a
                          className="action-button"
                          href={safeHref}
                          target={isRelative ? undefined : '_blank'}
                          rel={isRelative ? undefined : 'noopener noreferrer'}
                        >
                          {item.productType === 'PREVIEW_URL'
                            ? 'Open preview'
                            : item.productType === 'PULL_REQUEST'
                              ? 'View PR'
                              : 'Open link'}
                        </a>
                      )
                    })()}
                    {item.runId && onOpenRun && (
                      <button type="button" className="text-button" onClick={() => onOpenRun(item.runId!)}>
                        View run #{item.runId.slice(0, 8)}
                      </button>
                    )}
                    {!item.isPrimary && !unavailable && (
                      <button
                        type="button"
                        className="text-button"
                        disabled={action.busy}
                        onClick={() => handleSetPrimary(item)}
                      >
                        Set primary
                      </button>
                    )}
                  </div>
                </li>
              )
            })}
          </ul>
        )
      )}
      {reviewProduct && <Dialog title="Review deliverable" className="deliverable-dialog" onClose={() => setReviewProductId(undefined)}>
        <DeliverableReview key={reviewProduct.id} token={token} companyId={companyId} taskId={task.id}
          product={reviewProduct} onChanged={onChanged} />
      </Dialog>}
    </section>
  )
}
