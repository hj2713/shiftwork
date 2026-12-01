import { useCallback, useState } from 'react'
import { fetchAgentBudget, fetchAgentCosts, upsertAgentBudget } from './api'
import type { BillingModel, CostWindow } from './types'
import { ActionError, LoadError, useAction } from './WorkspaceControls'
import { useResource } from './workspaceData'

const windows: { id: CostWindow; label: string }[] = [
  { id: 'MTD', label: 'Month to date' }, { id: '7D', label: 'Last 7 days' }, { id: '30D', label: 'Last 30 days' },
  { id: 'YTD', label: 'Year to date' }, { id: 'ALL', label: 'All time' }, { id: 'CUSTOM', label: 'Custom dates' },
]
const usd = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' })

export function costLabel(value: number | null, billing?: BillingModel): string {
  if (billing === 'SUBSCRIPTION_ALLOWANCE') return 'Subscription (allowance)'
  if (billing === 'LOCAL_BYO') return 'Local BYO'
  if (billing === 'MANUAL_UNKNOWN' || value == null) return 'Unknown'
  return usd.format(value)
}

export function AgentCostsTab({ token, agentId }: { token: string; agentId: string }) {
  const [window, setWindow] = useState<CostWindow>('MTD')
  const [range, setRange] = useState<{ from: string; to: string }>()
  const [message, setMessage] = useState('')
  const costs = useResource(useCallback((signal) => {
    if (window === 'CUSTOM' && !range) return Promise.resolve(null)
    return fetchAgentCosts(token, agentId, window, range, signal)
  }, [token, agentId, window, range]))
  const data = costs.state.status === 'ready' ? costs.state.data : null

  return <section className="work-panel work-stack">
    <h2>Execution costs</h2>
    <div className="work-form"><label>Time period<select value={window} onChange={(event) => {
      setWindow(event.target.value as CostWindow)
      setRange(undefined)
      setMessage('')
    }}>{windows.map(({ id, label }) => <option key={id} value={id}>{label}</option>)}</select></label></div>
    {window === 'CUSTOM' && <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const form = new FormData(event.currentTarget)
      const from = String(form.get('from'))
      const to = String(form.get('to'))
      if (from > to) { setMessage('The end date must be on or after the start date.'); return }
      setMessage('')
      setRange({ from: new Date(`${from}T00:00:00`).toISOString(), to: new Date(`${to}T23:59:59.999`).toISOString() })
    }}>
      <div className="work-fields"><label>From<input name="from" type="date" required /></label><label>To<input name="to" type="date" required /></label></div>
      <ActionError message={message} /><div><button className="action-button">Apply dates</button></div>
    </form>}
    {costs.state.status === 'loading' && <p role="status">Loading costs…</p>}
    {costs.state.status === 'error' && <LoadError error={costs.state.error} onRetry={costs.reload} />}
    {data && <>
      <dl className="work-definition">
        <div><dt>Metered API spend</dt><dd>{costLabel(data.totalUsdSpend)}</dd></div>
        <div><dt>Ledger entries</dt><dd>{data.ledgerEventCount.toLocaleString()}</dd></div>
        <div><dt>Tokens</dt><dd>{data.tokenBreakdown.input.toLocaleString()} input ({data.tokenBreakdown.cached.toLocaleString()} cached) · {data.tokenBreakdown.output.toLocaleString()} output</dd></div>
        <div><dt>Runs</dt><dd>{data.runSplit.apiRuns} API · {data.runSplit.subscriptionRuns} subscription · {data.runSplit.localByoRuns} local · {data.runSplit.manualRuns} manual</dd></div>
      </dl>
      <h3>By model</h3>
      {data.byModel.length ? <ul className="work-list">{data.byModel.map((model) => <li className="work-row" key={JSON.stringify([model.provider, model.modelId, model.billingModel])}>
        <div><strong>{model.provider ?? 'Unknown'} / {model.modelId ?? 'Unknown'}</strong>
          <p className="work-meta">{model.runsCount} runs · {model.totalTokens.toLocaleString()} tokens</p></div>
        <span>{costLabel(model.estimatedCostUsd, model.billingModel)}</span>
      </li>)}</ul> : <p>No recorded usage in this period.</p>}
    </>}
  </section>
}

export function AgentBudgetTab({ token, agentId }: { token: string; agentId: string }) {
  const budget = useResource(useCallback((signal) => fetchAgentBudget(token, agentId, signal), [token, agentId]))
  const action = useAction()
  const [saved, setSaved] = useState(false)
  const data = budget.state.status === 'ready' ? budget.state.data : null
  const ratio = data?.monthlyLimitUsd && data.currentSpendUsd != null ? data.currentSpendUsd / data.monthlyLimitUsd : null
  return <section className="work-panel work-stack">
    <h2>Execution budget</h2>
    {budget.state.status === 'loading' && <p role="status">Loading budget…</p>}
    {budget.state.status === 'error' && <LoadError error={budget.state.error} onRetry={budget.reload} />}
    {data && <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const form = new FormData(event.currentTarget)
      const cap = String(form.get('cap')).trim()
      const warnPct = Number(form.get('warn'))
      const hardPausePct = Number(form.get('pause'))
      setSaved(false)
      if (warnPct > hardPausePct) { action.setMessage('Set the warning at or below the pause threshold.'); return }
      void action.run(() => upsertAgentBudget(token, agentId, {
        monthlyLimitUsd: cap === '' ? null : Number(cap), warnPct, hardPausePct,
      }), (next) => { budget.setData(next); setSaved(true) })
    }}>
      <p>Current metered spend {costLabel(data.currentSpendUsd)}</p>
      {ratio !== null && <label>Budget used · {Math.round(ratio * 100)}%<progress value={Math.min(1, ratio)} max={1} /></label>}
      <div className="work-fields">
        <label>Monthly limit (USD)<input type="number" name="cap" min="0.01" step="0.01" placeholder="No limit" defaultValue={data.monthlyLimitUsd ?? ''} /></label>
        <label>Warn at (%)<input required type="number" name="warn" min="1" max="100" defaultValue={data.warnPct} /></label>
        <label>Pause at (%)<input required type="number" name="pause" min="1" max="100" defaultValue={data.hardPausePct} /></label>
      </div>
      <ActionError message={action.message} />
      {saved && <p role="status">Budget saved.</p>}
      <div><button className="primary-button" disabled={action.busy}>Save budget</button></div>
    </form>}
  </section>
}
