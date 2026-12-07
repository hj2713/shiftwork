import { useCallback, useEffect, useState } from 'react'
import { ApiError, fetchRunVerification, fetchVerificationScreenshot } from './api'
import type { RunVerificationSummary, VerificationStatus } from './types'
import { Badge, Dialog, labelFor, LoadError } from './WorkspaceControls'
import { useResource } from './workspaceData'

type EvidenceScope = { token: string; companyId: string; runId: string }

function VerdictBadge({ verdict, label }: { verdict: string; label?: string }) {
  return <Badge value={label ?? labelFor(verdict)} tone={verdict === 'PASSED' || verdict === 'PASS' ? 'success'
    : verdict === 'FAILED' || verdict === 'FAIL' ? 'warning' : undefined} />
}

function ScreenshotThumbnail({ token, companyId, runId, label, artifactId }: EvidenceScope & { label: string; artifactId: string }) {
  const [attempt, setAttempt] = useState(0)
  const [state, setState] = useState<{ url?: string; failed?: boolean }>({})
  const [expanded, setExpanded] = useState(false)

  useEffect(() => {
    const controller = new AbortController()
    let url: string | undefined
    setState({})
    fetchVerificationScreenshot(token, companyId, runId, artifactId, controller.signal).then((blob) => {
      if (controller.signal.aborted) return
      url = URL.createObjectURL(blob)
      setState({ url })
    }).catch(() => {
      if (!controller.signal.aborted) setState({ failed: true })
    })
    return () => {
      controller.abort()
      if (url) URL.revokeObjectURL(url)
    }
  }, [token, companyId, runId, artifactId, attempt])

  if (state.failed) return <button className="action-button" type="button" onClick={() => setAttempt((value) => value + 1)}>
    Retry {label} screenshot
  </button>

  if (!state.url) return <p className="work-meta" role="status">Loading {label} screenshot…</p>

  return <>
    <button className="review-thumbnail" type="button" onClick={() => setExpanded(true)} aria-label={`Expand ${label} screenshot`}>
      <img src={state.url} alt={`${label} browser screenshot`} onError={() => setState({ failed: true })} />
    </button>
    {expanded && <Dialog title={`${label} screenshot`} className="review-screenshot-dialog" onClose={() => setExpanded(false)}>
      <img src={state.url} alt={`${label} browser screenshot`} />
    </Dialog>}
  </>
}

const browserStatusLabels: Record<VerificationStatus, string> = {
  PASSED: 'Browser checks passed', FAILED: 'Failed verification', RUNNING: 'Verifying',
  PENDING: 'Verification pending', NONE: 'Unverified',
}

function EvidenceScorecard({ summary, ...scope }: EvidenceScope & { summary: RunVerificationSummary | null }) {
  const browser = summary?.latestVerification
  const browserStatus = summary?.verificationStatus ?? 'NONE'
  const verified = Boolean(summary?.verifiedInBrowser && browserStatus === 'PASSED' && browser?.status === 'PASSED')
  const contract = summary?.frozenContract
  const rounds = summary?.evaluationRounds ?? []

  return <div className="work-stack">
    <section className="work-stack">
      <div className="work-heading">
        <h3>Verification evidence</h3>
        <VerdictBadge verdict={browserStatus} label={verified ? 'Verified in real browser' : browserStatusLabels[browserStatus]} />
      </div>
      {browser ? <>
        <dl className="review-metrics">
          <div><dt>Console errors</dt><dd>{browser.consoleErrorCount}</dd></div>
          <div><dt>Page errors</dt><dd>{browser.pageErrorCount}</dd></div>
          <div><dt>Failed assets</dt><dd>{browser.failedAssetCount}</dd></div>
          <div><dt>Broken images</dt><dd>{browser.brokenImageCount}</dd></div>
        </dl>
        {browser.checks.length > 0 && <ul className="review-checks review-viewport-checks">{browser.checks.map((check) => {
          const label = `${labelFor(check.viewport)} ${check.width} × ${check.height} · ${check.route}`
          return <li className="work-stack" key={`${check.viewport}:${check.route}`}>
            <div className="work-heading"><strong>{label}</strong><VerdictBadge verdict={check.passed ? 'PASSED' : 'FAILED'} /></div>
            <p className="work-meta">
              {check.httpStatus > 0 ? `HTTP ${check.httpStatus}` : 'No HTTP response'} · {check.consoleErrorCount} console errors · {check.pageErrorCount} page errors · {check.failedAssetCount} failed assets · {check.brokenImageCount} broken images
              {check.horizontalOverflow && ' · Horizontal overflow'}
            </p>
            {check.screenshotArtifactId && <ScreenshotThumbnail {...scope} key={check.screenshotArtifactId} label={label} artifactId={check.screenshotArtifactId} />}
          </li>
        })}</ul>}
      </> : <p className="work-meta">No browser verification evidence is available for this run.</p>}
    </section>
    <section className="work-stack">
      <div className="work-heading"><h3>Independent evaluator</h3>
        {summary && summary.evaluationStatus !== 'NONE' && <VerdictBadge verdict={summary.evaluationStatus} />}
      </div>
      {contract && <>
        <h4>Frozen acceptance checklist <span className="work-meta">· Contract v{contract.contractVersion}</span></h4>
        <ul className="review-checks">{contract.criteria.map((criterion) => <li key={criterion.id}>
          <strong>{criterion.title}</strong>{criterion.required && <span className="work-meta"> · Required</span>}
          {criterion.description && <p className="work-meta">{criterion.description}</p>}
        </li>)}</ul>
      </>}
      {rounds.length === 0 ? <p className="work-meta">No evaluation rounds reported yet.</p>
        : <ol className="review-checks">{rounds.map((round) => <li key={round.roundNumber}>
          <div className="work-heading"><strong>Attempt {round.roundNumber}</strong><VerdictBadge verdict={round.status} /></div>
          {round.summary && <p className="work-prose">{round.summary}</p>}
          {round.findings.length > 0 && <ul className="review-checks">{round.findings.map((finding, index) => <li key={index}>
            <strong>{finding.title}</strong>
            <p className="work-meta">{[finding.severity, finding.viewport, finding.route].filter(Boolean).join(' · ')}</p>
          </li>)}</ul>}
          {(round.criteriaResults.length > 0 || round.findings.some((finding) => finding.reproductionSteps)) && <details className="work-details">
            <summary>View evaluation details</summary>
            <ul className="review-checks">{round.criteriaResults.map((result) => <li key={result.criterionId}>
              <div className="work-heading">
                <span>{contract?.criteria.find((criterion) => criterion.id === result.criterionId)?.title ?? result.criterionId}</span>
                <VerdictBadge verdict={result.status} />
              </div>
              {result.evidence && <p className="work-prose">{result.evidence}</p>}
              {result.notes && <p className="work-meta">{result.notes}</p>}
            </li>)}
            {round.findings.map((finding, index) => finding.reproductionSteps && <li key={`finding-${index}`}>
              <strong>{finding.title}</strong><p className="work-prose">{finding.reproductionSteps}</p>
            </li>)}</ul>
          </details>}
        </li>)}</ol>}
    </section>
  </div>
}

export function DeliverableEvidence({ token, companyId, runId }: EvidenceScope) {
  const verification = useResource(useCallback(async (signal) => {
    try {
      return await fetchRunVerification(token, companyId, runId, signal)
    } catch (error) {
      if (error instanceof ApiError && error.status === 404) return null
      throw error
    }
  }, [token, companyId, runId]))

  if (verification.state.status === 'loading') return <p role="status">Loading verification evidence…</p>
  if (verification.state.status === 'error') return <LoadError error={verification.state.error} onRetry={verification.reload} />
  return <EvidenceScorecard token={token} companyId={companyId} runId={runId} summary={verification.state.data} />
}
