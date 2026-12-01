import { useCallback, useState } from 'react'
import { ApiError, fetchRunSpillPage } from './api'
import { Dialog, LoadError } from './WorkspaceControls'
import { useResource } from './workspaceData'

export function spillSize(bytes: number) {
  if (bytes >= 1_000_000) return `${(bytes / 1_000_000).toFixed(1)} MB`
  if (bytes >= 1000) return `${(bytes / 1000).toFixed(1)} KB`
  return `${bytes} B`
}

export function RunSpillLog({ token, companyId, runId, spillId, onClose }: {
  token: string; companyId: string; runId: string; spillId: string; onClose: () => void
}) {
  const [query, setQuery] = useState<{ grep: string; cursors: string[] }>({ grep: '', cursors: ['0'] })
  const cursor = query.cursors.at(-1)!
  const grep = query.grep
  const log = useResource(useCallback((signal) => fetchRunSpillPage(token, companyId, runId, spillId,
    grep ? { grep, limit: 100, cursor: cursor === '0' ? undefined : cursor }
      : { byteOffset: Number(cursor), maxBytes: 16_384 }, signal), [token, companyId, runId, spillId, cursor, grep]))
  const page = log.state.status === 'ready' ? log.state.data : null
  const error = log.state.status === 'error' ? log.state.error : null

  return <Dialog title="Full log" onClose={onClose}>
    <div className="work-stack">
      <form className="work-form" onSubmit={(event) => {
        event.preventDefault()
        const grep = String(new FormData(event.currentTarget).get('grep') ?? '')
        setQuery({ grep, cursors: ['0'] })
      }}>
        <label>Search with a regular expression<input name="grep" type="search" maxLength={512} /></label>
        <div><button className="action-button">Search log</button></div>
      </form>
      {log.state.status === 'loading' && <p role="status">Loading log…</p>}
      {error instanceof ApiError && error.status === 410 ? <p role="alert">This log has expired.</p>
        : error instanceof ApiError && error.status === 404 ? <p role="alert">This log is unavailable.</p>
        : error ? <LoadError error={error} onRetry={log.reload} /> : null}
      {page && <>
        <p className="work-meta">{spillSize(page.byteSize)} · {page.lineCount.toLocaleString()} lines · Page {query.cursors.length}</p>
        {page.content ? <pre className="work-prose run-output">{page.content}</pre>
          : <p>{grep ? 'No matches on this page.' : 'This page is empty.'}</p>}
      </>}
      <div className="work-actions">
        <button type="button" className="action-button" disabled={query.cursors.length < 2}
          onClick={() => setQuery({ grep, cursors: query.cursors.slice(0, -1) })}>Previous page</button>
        <button type="button" className="action-button" disabled={!page?.hasMore || !page.nextCursor}
          onClick={() => page?.nextCursor && setQuery({ grep, cursors: [...query.cursors, page.nextCursor] })}>Next page</button>
      </div>
    </div>
  </Dialog>
}
