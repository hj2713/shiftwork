import { useCallback, useEffect, useState } from 'react'
import {
  fetchCloudEligibility, fetchCompanyConnections, fetchMyConnections, fetchRun, fetchRuntimeEngines, resolveAgentConnection, runAgentTest,
  updateAgent, verifyConnection, type AgentChanges,
} from './api'
import { providerLabels } from './ConnectionSettings'
import { connectionModeLabel, connectionVerificationFeedback, isPairedSubscription, runAuthModeLabel } from './connectionPresentation'
import { RunLiveActivity } from './RunLiveActivity'
import { RunWorkspaceStatus } from './RunWorkspaceStatus'
import { settingsPath } from './router'
import { isTerminal, RunFailure, RunRemediation } from './TaskWorkspace'
import type { Agent, BillingModel, ConnectionAuthKind, ConnectionResolutionStep, EffectiveConnectionResolution, ProviderKind, TaskRun, ThinkingEffort } from './types'
import { ActionError, Badge, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { errorMessage, useResource } from './workspaceData'

const tiers: Record<ConnectionResolutionStep['tier'], string> = {
  TASK_OVERRIDE: 'Task override', AGENT_OVERRIDE: 'Agent override', DEPARTMENT_POOL: 'Department pool',
  RESPONSIBLE_USER_DEFAULT: 'Responsible user default', COMPANY_SHARED_POOL: 'Company shared pool',
  MANUAL_FALLBACK: 'Manual fallback',
}
export const billingLabels: Record<BillingModel, string> = {
  API_METERED: 'API metered', SUBSCRIPTION_ALLOWANCE: 'Subscription allowance',
  LOCAL_BYO: 'Local BYO', MANUAL_UNKNOWN: 'Manual · unknown cost',
}
const efforts: ThinkingEffort[] = ['AUTO', 'LOW', 'MEDIUM', 'HIGH']
const providers: ProviderKind[] = ['OPENAI', 'ANTHROPIC', 'GEMINI']
const connectionGroups: { label: string; kinds: ConnectionAuthKind[] }[] = [
  { label: 'API keys', kinds: ['LOCAL_API_KEY', 'SERVER_API_KEY'] },
  { label: 'Paired local subscriptions', kinds: ['LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_CLAUDE_SUBSCRIPTION', 'LOCAL_ANTIGRAVITY_SUBSCRIPTION'] },
  { label: 'Cloud subscriptions', kinds: ['CLOUD_SIWC_OAUTH'] },
]

export function AgentRuntimeTab({ token, companyId, agent, onSaved }: {
  token: string; companyId: string; agent: Agent; onSaved: (agent: Agent) => void
}) {
  const { id } = agent
  const resolution = useResource(useCallback((signal) => resolveAgentConnection(token, companyId, id, signal), [token, companyId, id, agent.updatedAt]))
  const current = resolution.state.status === 'ready' ? resolution.state.data : undefined

  return <div className="work-stack">
    <section className="work-panel work-stack"><h2>Effective connection</h2>
      {resolution.state.status === 'loading' && <p role="status">Checking connection…</p>}
      {resolution.state.status === 'error' && <LoadError error={resolution.state.error} onRetry={resolution.reload} />}
      {current && <ConnectionInspector companyId={companyId} resolution={current} />}
      {current && <div><button className="action-button" type="button" onClick={resolution.reload}>Refresh connection</button></div>}
    </section>
    <ExecutionForm key={`execution-${agent.updatedAt}`} token={token} companyId={companyId} agent={agent} onSaved={onSaved} resolution={current} />
    <AgentTest token={token} companyId={companyId} agent={agent} />
    <HeartbeatForm key={`heartbeat-${agent.updatedAt}`} token={token} companyId={companyId} agent={agent} onSaved={onSaved} />
  </div>
}

function ConnectionInspector({ resolution, companyId }: { resolution: EffectiveConnectionResolution; companyId: string }) {
  const { resolvedConnection: connection } = resolution
  return <>
    <dl className="work-definition">
      <div><dt>Winning tier</dt><dd>{tiers[resolution.winningTier]}</dd></div>
      <div><dt>Connection</dt><dd>{connection ? [connection.label, connection.runnerName].filter(Boolean).join(' · ') : 'No active connection'}</dd></div>
      {connection && <div><dt>Auth mode</dt><dd>{connectionModeLabel(connection.authKind, Boolean(connection.runnerId))}</dd></div>}
      <div><dt>Credential owner</dt><dd>{resolution.credentialOwnerLabel || 'None'}</dd></div>
      <div><dt>Billing model</dt><dd><Badge value={billingLabels[resolution.billingModel]} /></dd></div>
    </dl>
    {!connection && <p className="work-warning">No active connection. Tasks will queue or offer Manual Handoff. <WorkspaceLink href={settingsPath(companyId, 'connections')}>Open connections</WorkspaceLink>.</p>}
    {connection?.health === 'OFFLINE' && <OfflineRunner companyId={companyId} connection={connection} />}
    {connection?.health === 'NEEDS_REAUTH' && <p className="work-warning">This connection needs reauthorization. <WorkspaceLink href={settingsPath(companyId, 'connections')}>Open connections</WorkspaceLink>.</p>}
    {resolution.blockedReason && <p>{resolution.blockedReason}</p>}
    <details className="work-details"><summary>Resolution trace</summary>
      <ul className="work-list">{resolution.trace.map((step, index) => <li key={index} className="work-row">
        <div><strong>{tiers[step.tier]}</strong><p>{step.connectionLabel && `${step.connectionLabel} · `}{step.reason}</p></div>
        <Badge value={step.matched ? 'Matched' : 'Skipped'} />
      </li>)}</ul>
    </details>
  </>
}

function OfflineRunner({ companyId, connection }: {
  companyId: string; connection: NonNullable<EffectiveConnectionResolution['resolvedConnection']>
}) {
  return <aside className="work-warning work-stack">
    <strong>{connection.runnerName ? `${connection.runnerName} is offline` : 'The local runner is offline'}</strong>
    <p>{isPairedSubscription(connection.authKind)
      ? 'Start the Shiftwork runner on the paired device to use this subscription.'
      : 'Start the Shiftwork runner on the paired device to use this connection.'}</p>
    <div><WorkspaceLink href={settingsPath(companyId, 'runners')}>Manage local runners</WorkspaceLink></div>
  </aside>
}

function ExecutionForm({ token, companyId, agent, onSaved, resolution }: {
  token: string; companyId: string; agent: Agent; onSaved: (agent: Agent) => void; resolution?: EffectiveConnectionResolution
}) {
  const [provider, setProvider] = useState<ProviderKind>(agent.provider === 'MANUAL' ? 'OPENAI' : agent.provider)
  const [mode, setMode] = useState(agent.provider === 'MANUAL' || agent.preferredAuthKind === 'MANUAL_HANDOFF' ? 'manual'
    : agent.connectionOverrideId ? 'pinned' : 'default')
  const [pinned, setPinned] = useState(agent.connectionOverrideId ?? '')
  const [engineId, setEngineId] = useState(agent.engineId ?? '')
  const [model, setModel] = useState(agent.modelId ?? '')
  const [models, setModels] = useState<{ connectionId: string; values: string[] }>()
  const action = useAction()
  const probe = useAction()
  const needsConnections = mode === 'pinned'
  const connections = useResource(useCallback(async (signal) => needsConnections
    ? (await Promise.all([fetchMyConnections(token, signal), fetchCompanyConnections(token, companyId, signal)])).flat()
    : [], [token, companyId, needsConnections]))
  const choices = connections.state.status === 'ready' ? connections.state.data.filter(
    (item) => item.provider === provider && (item.health !== 'DISABLED' || item.id === agent.connectionOverrideId)) : []
  const selected = choices.find((item) => item.id === pinned)
  const resolved = resolution?.resolvedConnection
  const effective = mode === 'pinned' ? selected
    : mode === 'default' && provider === resolved?.provider && !agent.connectionOverrideId ? resolved : undefined
  const catalog = useResource(useCallback((signal) => fetchRuntimeEngines(token, companyId, signal), [token, companyId]))
  const engines = catalog.state.status === 'ready' ? catalog.state.data.filter((engine) => engine.provider === provider) : []
  const engine = engineId ? engines.find((candidate) => candidate.engineId === engineId) : engines.find((candidate) => !candidate.experimental)
  const authMismatch = Boolean(effective && engine && !engine.supportedAuthKinds.includes(effective.authKind))
  const providerMismatch = mode === 'default' && resolved && resolved.provider !== provider
  const supportsWeb = effective?.capabilities.supportsWebSearch === true
  const modelsForConnection = models && models.connectionId === effective?.id ? models.values : []

  return <section className="work-panel work-stack"><h2>Execution settings</h2>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      if (needsConnections && !selected) { action.setMessage('Choose a connection for this provider.'); return }
      const data = new FormData(event.currentTarget)
      const input: AgentChanges = {
        provider: mode === 'manual' ? 'MANUAL' : provider,
        preferredAuthKind: mode === 'manual' ? 'MANUAL_HANDOFF' : selected?.authKind ?? null,
        connectionOverrideId: selected?.id ?? null,
        useResponsibleUserDefault: mode === 'default',
        modelId: mode === 'manual' ? null : model.trim() || null,
        timeoutSec: Number(data.get('timeoutSec')),
        graceSec: Number(data.get('graceSec')),
      }
      if (catalog.state.status === 'ready' || mode === 'manual' || provider !== agent.provider) input.engineId = mode === 'manual' ? null : engineId || null
      if (data.has('thinkingEffort')) input.thinkingEffort = String(data.get('thinkingEffort')) as ThinkingEffort
      if (supportsWeb) input.permissions = { ...agent.permissions, canWebSearch: data.has('webSearch') }
      void action.run(() => updateAgent(token, companyId, agent.id, input), onSaved)
    }}>
      <div className="work-fields">
        {mode !== 'manual' && <label>Runtime<select value={provider} onChange={(event) => {
          setProvider(event.target.value as ProviderKind); setEngineId(''); setPinned(''); setModel('')
        }}>
          {providers.map((value) => <option key={value} value={value}>{providerLabels[value]}</option>)}
          {provider === 'CUSTOM_OPENAI_COMPATIBLE' && <option value={provider}>{providerLabels[provider]}</option>}
        </select></label>}
        <label>Authentication<select value={mode} onChange={(event) => { setMode(event.target.value); setModel('') }}>
          <option value="default">Responsible user's default</option><option value="pinned">Choose a connection</option><option value="manual">Manual handoff</option>
        </select></label>
      </div>
      {needsConnections && <>
        {connections.state.status === 'loading' && <p role="status">Loading connections…</p>}
        {connections.state.status === 'error' && <LoadError error={connections.state.error} onRetry={connections.reload} />}
        {connections.state.status === 'ready' && <label>Connection<select required value={pinned} onChange={(event) => { setPinned(event.target.value); setModel('') }}>
          <option value="">Choose a connection</option>
          {connectionGroups.map(({ label, kinds }) => {
            const group = choices.filter((item) => kinds.includes(item.authKind))
            return group.length > 0 && <optgroup key={label} label={label}>
              {group.map((item) => <option key={item.id} value={item.id}>
                {item.label} · {connectionModeLabel(item.authKind, Boolean(item.runnerId))}
              </option>)}
            </optgroup>
          })}
        </select></label>}
        {selected?.health === 'OFFLINE' && selected.id !== resolved?.id && <OfflineRunner companyId={companyId} connection={selected} />}
      </>}
      {mode !== 'manual' && <>
        {providerMismatch && <p className="work-warning">The current connection uses {providerLabels[resolved.provider]}. Runs may wait until a {providerLabels[provider]} connection is set as the default or selected here.</p>}
        {catalog.state.status === 'loading' && <p className="work-meta">Loading runtime engines…</p>}
        {catalog.state.status === 'error' && <div className="work-actions">
          <p className="work-meta">Runtime engine choices are unavailable.</p>
          <button type="button" className="action-button" onClick={catalog.reload}>Retry engines</button>
        </div>}
        {(engines.length > 0 || (catalog.state.status === 'ready' && engineId)) && <label>Runtime engine<select value={engineId} onChange={(event) => setEngineId(event.target.value)}>
          <option value="">Automatic</option>
          {engineId && !engine && <option value={engineId}>Configured engine unavailable</option>}
          {engines.map((item) => <option key={item.engineId} value={item.engineId} disabled={Boolean(effective && !item.supportedAuthKinds.includes(effective.authKind) && item.engineId !== engineId)}>
            {item.displayName}{item.experimental ? ' (experimental)' : ''}
          </option>)}
        </select></label>}
        {engine && <div className="work-actions">
          <Badge value={effective?.runnerId ? 'Paired local runner'
            : engine.requiresLocalRunner ? 'Requires local runner'
              : engine.availableOnServer ? 'Available on server' : 'Unavailable on server'} />
        </div>}
        {effective && <ExecutionLocation token={token} companyId={companyId} authKind={effective.authKind}
          paired={Boolean(effective.runnerId)} />}
        {authMismatch && <p className="work-warning">This engine does not support the selected connection’s authentication. Choose another engine or connection.</p>}
        <div className="work-fields">
          <label>Model{modelsForConnection.length ? <select value={model} onChange={(event) => setModel(event.target.value)}>
            <option value="">Connection default</option>
            {model && !modelsForConnection.includes(model) && <option value={model}>{model}</option>}
            {modelsForConnection.map((value) => <option key={value} value={value}>{value}</option>)}
          </select> : <input value={model} maxLength={120} onChange={(event) => setModel(event.target.value)} placeholder="Connection default" />}</label>
          <label>Thinking effort<select name="thinkingEffort" defaultValue={agent.thinkingEffort}
            disabled={effective?.capabilities.supportsThinkingEffort === false}>
            {efforts.map((value) => <option key={value} value={value}>{labelFor(value)}</option>)}
          </select></label>
        </div>
        {effective && <div className="work-actions"><button type="button" className="action-button" disabled={probe.busy}
          onClick={() => void probe.run(() => verifyConnection(token, effective.id), (result) => {
            setModels({ connectionId: effective.id, values: result.availableModels })
            if (!result.availableModels.length) probe.setMessage(result.health === 'HEALTHY'
              ? 'No models were returned by this connection.' : connectionVerificationFeedback[result.health])
          }, 'Could not load models for this connection. Try again.')}>Load available models</button></div>}
        <ActionError message={probe.message} />
        <label className="work-check"><input name="webSearch" type="checkbox" disabled={!supportsWeb}
          defaultChecked={agent.permissions.canWebSearch} />Enable web search</label>
        {!supportsWeb && <p className="work-meta">Web search requires a connection that supports it.</p>}
      </>}
      <div className="work-fields">
        <label>Timeout (sec)<input required type="number" name="timeoutSec" min="0" max="3600" defaultValue={agent.timeoutSec} /></label>
        <label>Grace period (sec)<input required type="number" name="graceSec" min="0" max="120" defaultValue={agent.graceSec} /></label>
      </div>
      <ActionError message={action.message} />
      <div><button className="primary-button" disabled={action.busy || authMismatch || (needsConnections && !selected)}>Save execution settings</button></div>
    </form>
  </section>
}

function ExecutionLocation({ token, companyId, authKind, paired }: {
  token: string; companyId: string; authKind: ConnectionAuthKind; paired: boolean
}) {
  const eligibility = useResource(useCallback((signal) =>
    fetchCloudEligibility(token, companyId, authKind, signal), [token, companyId, authKind]))
  const localOnly = isPairedSubscription(authKind)
  const cloudAllowed = !localOnly && eligibility.state.status === 'ready'
    && eligibility.state.data.authKind === authKind && eligibility.state.data.cloudSandboxAllowed

  return <div className="work-stack">
    <h3>Execution location</h3>
    <div className="work-actions">
      {paired && <Badge value="Local paired runner" />}
      <Badge value={cloudAllowed ? 'Cloud-eligible connection' : localOnly ? 'Cloud unavailable' : 'Cloud eligibility'} />
    </div>
    {localOnly ? <p className="work-meta">This subscription requires a paired local runner.</p>
      : eligibility.state.status === 'loading' ? <p className="work-meta" role="status">Checking Shiftwork Cloud Sandbox eligibility…</p>
        : eligibility.state.status === 'error' ? <div className="work-actions">
          <p className="work-meta">Cloud eligibility is unavailable.</p>
          <button type="button" className="action-button" onClick={eligibility.reload}>Retry eligibility check</button>
        </div> : <p className="work-meta">{cloudAllowed
          ? 'This authentication can be used with a Shiftwork Cloud Sandbox.'
          : 'This connection is ineligible for Shiftwork Cloud Sandbox execution.'}</p>}
  </div>
}

function HeartbeatForm({ token, companyId, agent, onSaved }: {
  token: string; companyId: string; agent: Agent; onSaved: (agent: Agent) => void
}) {
  const action = useAction()
  const { heartbeat } = agent
  return <section className="work-panel work-stack"><h2>Heartbeat schedule</h2>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const data = new FormData(event.currentTarget)
      const timezone = String(data.get('timezone')).trim() || null
      const shiftStartLocal = String(data.get('shiftStartLocal')) || null
      const shiftEndLocal = String(data.get('shiftEndLocal')) || null
      if (timezone) {
        try { new Intl.DateTimeFormat('en', { timeZone: timezone }) }
        catch { action.setMessage('Enter an IANA time zone such as America/New_York.'); return }
      }
      if ((shiftStartLocal || shiftEndLocal) && (!timezone || !shiftStartLocal || !shiftEndLocal || shiftStartLocal === shiftEndLocal)) {
        action.setMessage('Set a time zone and different start and end times for working hours.')
        return
      }
      void action.run(() => updateAgent(token, companyId, agent.id, { heartbeat: {
        ...heartbeat, enabled: data.has('enabled'), wakeOnDemand: data.has('wakeOnDemand'),
        skipWhenNoActionableWork: data.has('skip'), intervalSec: Number(data.get('intervalSec')),
        cooldownSec: Number(data.get('cooldownSec')), maxConcurrentRuns: Number(data.get('maxConcurrentRuns')),
        timezone, shiftStartLocal, shiftEndLocal,
      } }), onSaved)
    }}>
      <label className="work-check"><input type="checkbox" name="enabled" defaultChecked={heartbeat.enabled} />Enable heartbeat schedule</label>
      <div className="work-fields">
        <label>Interval (sec)<input type="number" name="intervalSec" required min="30" max="86400" defaultValue={heartbeat.intervalSec} /></label>
        <label>Cooldown (sec)<input type="number" name="cooldownSec" required min="0" max="3600" defaultValue={heartbeat.cooldownSec} /></label>
        <label>Maximum concurrent runs<input type="number" name="maxConcurrentRuns" required min="1" max="20" defaultValue={heartbeat.maxConcurrentRuns} /></label>
      </div>
      <h3>Working hours</h3>
      <div className="work-fields">
        <label>Time zone<input name="timezone" maxLength={64} defaultValue={heartbeat.timezone ?? ''} placeholder="America/New_York" /></label>
        <label>Shift starts<input type="time" name="shiftStartLocal" defaultValue={heartbeat.shiftStartLocal ?? ''} /></label>
        <label>Shift ends<input type="time" name="shiftEndLocal" defaultValue={heartbeat.shiftEndLocal ?? ''} /></label>
      </div>
      <p className="work-meta">Leave start and end empty for an unrestricted schedule.</p>
      <label className="work-check"><input type="checkbox" name="wakeOnDemand" defaultChecked={heartbeat.wakeOnDemand} />Wake on demand</label>
      <label className="work-check"><input type="checkbox" name="skip" defaultChecked={heartbeat.skipWhenNoActionableWork} />Skip timer when no actionable work</label>
      <ActionError message={action.message} />
      <div><button className="primary-button" disabled={action.busy}>Save schedule</button></div>
    </form>
  </section>
}

function AgentTest({ token, companyId, agent }: { token: string; companyId: string; agent: Agent }) {
  const action = useAction()
  const [result, setResult] = useState<TaskRun>()
  const [pollError, setPollError] = useState('')
  const [retry, setRetry] = useState(0)
  const status = result?.status
  const authMode = result && runAuthModeLabel(result)
  const polling = status !== undefined && !isTerminal(status) && status !== 'AWAITING_MANUAL'
  useEffect(() => {
    if (!result || !polling) return
    const controller = new AbortController()
    const timer = window.setTimeout(async () => {
      try {
        const next = await fetchRun(token, companyId, result.id, controller.signal)
        if (!controller.signal.aborted) setResult(next)
      } catch (error) {
        if (!controller.signal.aborted) setPollError(errorMessage(error))
      }
    }, 3000)
    return () => { controller.abort(); window.clearTimeout(timer) }
  }, [result, polling, token, companyId, retry])

  return <section className="work-panel work-stack">
    <div className="work-heading"><h2>Test your agent</h2>
      <button className="action-button" type="button" disabled={action.busy || polling || agent.status === 'PAUSED' || agent.status === 'ARCHIVED'}
        onClick={() => void action.run(() => runAgentTest(token, companyId, agent.id), (run) => { setPollError(''); setResult(run) })}>Run test</button></div>
    {(agent.status === 'PAUSED' || agent.status === 'ARCHIVED') && <p className="work-meta">This agent cannot start a test while {labelFor(agent.status).toLowerCase()}.</p>}
    {result && <div className="work-stack">
      <p role="status">{status === 'SUCCEEDED' ? 'Test passed' : isTerminal(result.status) ? `Test ${labelFor(result.status).toLowerCase()}` : labelFor(result.status)}
        {result.durationMs !== null ? ` · ${result.durationMs} ms` : ''}</p>
      {authMode && <div><Badge value={authMode} /></div>}
      <RunWorkspaceStatus run={result} compact />
      <RunFailure run={result} />
      <RunRemediation run={result} companyId={companyId} />
      {result.id && <RunLiveActivity token={token} companyId={companyId} run={result} />}
    </div>}
    {pollError && <div className="work-stack"><ActionError message={pollError} /><div><button type="button" className="action-button"
      onClick={() => { setPollError(''); setRetry((value) => value + 1) }}>Refresh test result</button></div></div>}
    <ActionError message={action.message} />
  </section>
}
