import { useCallback, useEffect, useRef, useState } from 'react'
import {
  cancelLocalChatGptAttempt, cancelLocalSubscriptionAttempt, completeLocalChatGptLogin, completeLocalSubscriptionLogin,
  createCompanyConnection, createMyConnection, createRunnerPairingCode, deleteConnection, deleteRunner,
  fetchCompanyConnections, fetchConnectionCapabilities, fetchLocalChatGptAttempt, fetchLocalSubscriptionAttempt,
  fetchMyConnections, fetchRunnerPairingStatus, fetchRunners, startLocalChatGptLogin, startLocalSubscriptionLogin,
  reconnectSiwcOAuth, startSiwcOAuth, submitLocalSubscriptionCode, updateConnection, verifyConnection,
} from './api'
import type {
  AiConnection, ConnectionAuthKind, ConnectionCapabilities, LocalChatGptAttempt, LocalRunner,
  LocalSubscriptionAttempt, LocalSubscriptionProvider, PairingCodeResponse, ProviderKind,
} from './types'
import { ActionError, Badge, codeDate, Dialog, labelFor, LoadError, useAction } from './WorkspaceControls'
import { copyText, errorMessage, useResource } from './workspaceData'
import { PersonalTools } from './PersonalTools'
import { connectionModeLabel, connectionVerificationFeedback, isPairedSubscription, reauthorizationHint } from './connectionPresentation'

export const providerLabels: Record<ProviderKind, string> = {
  OPENAI: 'OpenAI', ANTHROPIC: 'Anthropic', GEMINI: 'Gemini / Antigravity', MANUAL: 'Manual handoff',
  CUSTOM_OPENAI_COMPATIBLE: 'Custom OpenAI-compatible',
}
export const authLabels: Record<ConnectionAuthKind, string> = {
  LOCAL_CHATGPT_SUBSCRIPTION: 'ChatGPT subscription (this device)',
  LOCAL_CLAUDE_SUBSCRIPTION: 'Claude subscription (this device)',
  LOCAL_ANTIGRAVITY_SUBSCRIPTION: 'Antigravity subscription (this device)',
  LOCAL_API_KEY: 'Local API key',
  SERVER_API_KEY: 'Server API key',
  CLOUD_SIWC_OAUTH: 'Cloud ChatGPT subscription',
  MANUAL_HANDOFF: 'Manual handoff',
}
const keyProviders = ['OPENAI', 'ANTHROPIC', 'GEMINI'] as const
const capabilityLabels = {
  supportsStreaming: 'Streaming', supportsToolUse: 'Tools', supportsVision: 'Vision',
  supportsThinkingEffort: 'Thinking effort', supportsCancel: 'Cancellation',
  supportsResumeSession: 'Session resume', supportsWebSearch: 'Web search',
  supportsCostReporting: 'Cost reporting',
} as const
const defaultCapabilities: ConnectionCapabilities = {
  localChatGptLoginAvailable: false,
  localCodexCliAvailable: false,
  cloudChatGptOAuthAvailable: false,
  localClaudeLoginAvailable: false,
  localClaudeCliAvailable: false,
  localAntigravityLoginAvailable: false,
  localAntigravityCliAvailable: false,
}

function normalizeCapabilities(value: unknown): ConnectionCapabilities {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return defaultCapabilities
  const record = value as Partial<ConnectionCapabilities>
  return {
    localChatGptLoginAvailable: Boolean(record.localChatGptLoginAvailable),
    localCodexCliAvailable: Boolean(record.localCodexCliAvailable),
    cloudChatGptOAuthAvailable: Boolean(record.cloudChatGptOAuthAvailable),
    localClaudeLoginAvailable: Boolean(record.localClaudeLoginAvailable),
    localClaudeCliAvailable: Boolean(record.localClaudeCliAvailable),
    localAntigravityLoginAvailable: Boolean(record.localAntigravityLoginAvailable),
    localAntigravityCliAvailable: Boolean(record.localAntigravityCliAvailable),
  }
}

export function ConnectionsSettings({ token, companyId }: { token: string; companyId: string }) {
  const personal = useResource(useCallback((signal) => fetchMyConnections(token, signal), [token]))
  const shared = useResource(useCallback((signal) => fetchCompanyConnections(token, companyId, signal), [token, companyId]))
  const capabilities = useResource(useCallback(async (signal) => normalizeCapabilities(await fetchConnectionCapabilities(token, signal)), [token]))
  const caps = capabilities.state.status === 'ready' ? capabilities.state.data : defaultCapabilities
  const [editor, setEditor] = useState<{ shared: boolean; connection?: AiConnection }>()
  const [chatGptMode, setChatGptMode] = useState<'local' | 'cloud'>()
  const [cliProvider, setCliProvider] = useState<LocalSubscriptionProvider>()
  const [siwcBanner, setSiwcBanner] = useState<'connected' | 'error' | null>(() => {
    const value = new URLSearchParams(window.location.search).get('siwc')
    return value === 'connected' || value === 'error' ? value : null
  })

  useEffect(() => {
    if (!siwcBanner) return
    const url = new URL(window.location.href)
    url.searchParams.delete('siwc')
    url.searchParams.delete('reason')
    window.history.replaceState(window.history.state, '', url.pathname + url.search + url.hash)
  }, [siwcBanner])

  function openConnectChatGpt() {
    if (caps.cloudChatGptOAuthAvailable) setChatGptMode('cloud')
    else setChatGptMode('local')
  }

  return <div className="work-stack">
    {capabilities.state.status === 'error' && (
      <div className="work-warning work-stack" role="alert">
        <p>Could not load ChatGPT sign-in options from the backend. Check that the backend server is running and try again.</p>
        <div><button className="action-button" type="button" onClick={capabilities.reload}>Retry</button></div>
      </div>
    )}
    {siwcBanner === 'connected' && <p className="feedback feedback--success" role="status">ChatGPT subscription connected.</p>}
    {siwcBanner === 'error' && <p className="feedback" role="alert">Could not complete ChatGPT sign-in. Try connecting again.</p>}
    {[{ resource: personal, shared: false }, { resource: shared, shared: true }].map((group) => (
      <section key={String(group.shared)} className="work-panel work-stack">
        <div className="work-heading"><h2>{group.shared ? 'Company shared pool' : 'Your personal connections'}</h2>
          <div className="work-actions">
            {!group.shared && (caps.localChatGptLoginAvailable || caps.cloudChatGptOAuthAvailable) && (
              <button className="primary-button" type="button" onClick={openConnectChatGpt}>Connect ChatGPT</button>
            )}
            {!group.shared && caps.localClaudeLoginAvailable && (
              <button className="action-button" type="button" onClick={() => setCliProvider('claude')}>Connect Claude</button>
            )}
            {!group.shared && caps.localAntigravityLoginAvailable && (
              <button className="action-button" type="button" onClick={() => setCliProvider('antigravity')}>Connect Antigravity</button>
            )}
            <button className="action-button" type="button" onClick={() => setEditor({ shared: group.shared })}>
              {group.shared ? 'Add company API key' : 'Add personal connection'}
            </button>
          </div>
        </div>
        {group.shared && <p>Personal subscriptions can only be used by their owner. Add a company API key for shared agent pools.</p>}
        {group.resource.state.status === 'loading' && <p role="status">Loading connections…</p>}
        {group.resource.state.status === 'error' && <LoadError error={group.resource.state.error} onRetry={group.resource.reload} />}
        {group.resource.state.status === 'ready' && (group.resource.state.data.length ? <ul className="work-list">
          {group.resource.state.data.map((connection) => <ConnectionCard key={connection.id} token={token} connection={connection}
            reconnect={(!group.shared && caps.cloudChatGptOAuthAvailable && connection.authKind === 'CLOUD_SIWC_OAUTH')
              ? () => reconnectSiwcOAuth(token, connection.id, { companyId, returnOrigin: window.location.origin }) : undefined}
            onEdit={() => setEditor({ shared: group.shared, connection })}
            onChanged={(updated) => {
              const state = group.resource.state
              if (state.status === 'ready') group.resource.setData(updated
                ? state.data.map((item) => item.id === updated.id ? updated : item)
                : state.data.filter((item) => item.id !== connection.id))
            }} />)}
        </ul> : <p className="work-meta">No connections added.</p>)}
      </section>
    ))}
    <PersonalTools key={companyId} token={token} companyId={companyId} />
    {editor && <ConnectionEditor token={token} companyId={companyId} capabilities={caps} {...editor}
      onClose={() => setEditor(undefined)}
      onConnectChatGpt={(mode) => { setEditor(undefined); setChatGptMode(mode) }}
      onConnectLocalCli={(provider) => { setEditor(undefined); setCliProvider(provider) }}
      onSaved={() => { (editor.shared ? shared : personal).reload(); setEditor(undefined) }} />}
    {chatGptMode === 'local' && <ConnectChatGptDialog token={token} onClose={() => setChatGptMode(undefined)}
      onConnected={() => { personal.reload(); setChatGptMode(undefined) }} />}
    {chatGptMode === 'cloud' && <CloudChatGptDialog token={token} companyId={companyId} onClose={() => setChatGptMode(undefined)} />}
    {cliProvider && <ConnectLocalCliDialog token={token} provider={cliProvider} onClose={() => setCliProvider(undefined)}
      onConnected={() => { personal.reload(); setCliProvider(undefined) }} />}
  </div>
}

function ConnectionCard({ token, connection, reconnect, onEdit, onChanged }: {
  token: string; connection: AiConnection; onEdit: () => void; onChanged: (connection?: AiConnection) => void
  reconnect?: () => Promise<{ authorizeUrl: string }>
}) {
  const action = useAction()
  const [feedback, setFeedback] = useState('')
  const [removing, setRemoving] = useState(false)
  const capabilities = Object.entries(capabilityLabels).filter(([key]) => connection.capabilities[key as keyof typeof capabilityLabels])
  const needsReauth = connection.health === 'NEEDS_REAUTH'
  const canRotate = connection.authKind === 'SERVER_API_KEY'

  return <li className="work-row work-row--stack">
    <div className="work-heading"><div><h3>{connection.label}</h3>
      <p className="work-meta">{[providerLabels[connection.provider], connectionModeLabel(connection.authKind, Boolean(connection.runnerId)), connection.runnerName].filter(Boolean).join(' · ')}</p></div>
      <Badge value={needsReauth ? 'Reauthorization required' : labelFor(connection.health)} tone={connection.health === 'HEALTHY' ? 'success' : 'warning'} />
    </div>
    {needsReauth && <p className="work-warning" role="status">{reauthorizationHint(connection, Boolean(reconnect))}</p>}
    {connection.maskedKeyLast4 && connection.authKind === 'SERVER_API_KEY' && <p className="mono work-meta">Key ending in ••••{connection.maskedKeyLast4}</p>}
    {capabilities.length > 0 && <div className="work-actions">{capabilities.map(([key, name]) => <Badge key={key} value={name} />)}</div>}
    {connection.authKind === 'CLOUD_SIWC_OAUTH' && <div className="work-meta">
      {connection.capabilities.requiresStoreFalse && <p>Shiftwork disables OpenAI response storage for this connection.</p>}
      {connection.capabilities.supportsFileUpload === false && <p>File uploads are unavailable for this connection.</p>}
    </div>}
    <div className="work-actions">
      {reconnect && needsReauth && <button className="primary-button" type="button" disabled={action.busy}
        onClick={() => void action.run(reconnect, ({ authorizeUrl }) => window.location.assign(authorizeUrl),
          'Could not start ChatGPT sign-in. Try reconnecting again.')}>Reconnect</button>}
      <button className="action-button" type="button" disabled={action.busy || connection.health === 'DISABLED'}
        onClick={() => void action.run(() => verifyConnection(token, connection.id), (result) => {
          setFeedback(result.health === 'NEEDS_REAUTH' ? '' : connectionVerificationFeedback[result.health])
          onChanged({ ...connection, health: result.health, lastVerifiedAt: result.verifiedAt })
        }, 'Could not verify this connection. Try again.')}>Verify connection</button>
      <button className="action-button" type="button" disabled={action.busy} onClick={onEdit}>Edit connection</button>
      {canRotate && <button className={needsReauth ? 'primary-button' : 'action-button'} type="button" disabled={action.busy} onClick={onEdit}>Rotate key</button>}
      <button className="action-button" type="button" disabled={action.busy} onClick={() => setRemoving(true)}>Remove connection</button>
    </div>
    {feedback && <p role="status">{feedback}</p>}
    <ActionError message={action.message} />
    {removing && <Dialog title="Remove connection" onClose={() => setRemoving(false)}>
      <div className="work-stack"><p>Remove {connection.label}? Agents using it may need another connection.</p>
        <ActionError message={action.message} />
        <div className="work-actions"><button type="button" className="primary-button" disabled={action.busy}
          onClick={() => void action.run(() => deleteConnection(token, connection.id), () => onChanged())}>Remove connection</button></div>
      </div>
    </Dialog>}
  </li>
}

function ConnectionEditor({ token, companyId, shared, connection, capabilities, onSaved, onClose, onConnectChatGpt, onConnectLocalCli }: {
  token: string; companyId: string; shared: boolean; connection?: AiConnection
  capabilities: ConnectionCapabilities; onSaved: () => void; onClose: () => void
  onConnectChatGpt: (mode: 'local' | 'cloud') => void
  onConnectLocalCli: (provider: LocalSubscriptionProvider) => void
}) {
  const [auth, setAuth] = useState<ConnectionAuthKind>(connection?.authKind ?? 'SERVER_API_KEY')
  const [provider, setProvider] = useState<ProviderKind>(connection?.provider ?? 'OPENAI')
  const [runnerId, setRunnerId] = useState('')
  const [pairing, setPairing] = useState(false)
  const [useRemoteRunner, setUseRemoteRunner] = useState(false)
  const action = useAction()
  const secret = useRef<HTMLInputElement>(null)

  const localCliChoice: LocalSubscriptionProvider | undefined = connection || useRemoteRunner ? undefined
    : auth === 'LOCAL_CLAUDE_SUBSCRIPTION' && capabilities.localClaudeLoginAvailable ? 'claude'
      : auth === 'LOCAL_ANTIGRAVITY_SUBSCRIPTION' && capabilities.localAntigravityLoginAvailable ? 'antigravity' : undefined
  const browserSignInAvailable = auth === 'LOCAL_CHATGPT_SUBSCRIPTION' ? capabilities.localChatGptLoginAvailable
    : auth === 'LOCAL_CLAUDE_SUBSCRIPTION' ? capabilities.localClaudeLoginAvailable
      : auth === 'LOCAL_ANTIGRAVITY_SUBSCRIPTION' && capabilities.localAntigravityLoginAvailable
  const localDeviceSignIn = !connection && auth === 'LOCAL_CHATGPT_SUBSCRIPTION' && capabilities.localChatGptLoginAvailable && !useRemoteRunner
  const localInlineSignIn = localDeviceSignIn || Boolean(localCliChoice)
  const cloudOAuth = !connection && auth === 'CLOUD_SIWC_OAUTH'
  const needsRunner = !connection && (auth === 'LOCAL_API_KEY' || (isPairedSubscription(auth) && !localInlineSignIn))
  const runners = useResource(useCallback((signal) => needsRunner ? fetchRunners(token, companyId, signal) : Promise.resolve([]), [token, companyId, needsRunner]))
  const online = runners.state.status === 'ready' ? runners.state.data.filter((runner) =>
    runner.status === 'ONLINE' && runner.detectedProviders.includes(provider) && runner.supportedAuthKinds.includes(auth)) : []

  return <Dialog title={connection ? 'Edit connection' : shared ? 'Add company API key' : 'Add personal connection'} onClose={onClose}>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      if (localDeviceSignIn) {
        onConnectChatGpt('local')
        return
      }
      if (localCliChoice) {
        onConnectLocalCli(localCliChoice)
        return
      }
      if (cloudOAuth) {
        const data = new FormData(event.currentTarget)
        const label = String(data.get('label')).trim() || 'ChatGPT subscription'
        void action.run(() => startSiwcOAuth(token, {
          companyId, label, isDefault: data.has('isDefault'), returnOrigin: window.location.origin,
        }), ({ authorizeUrl }) => { window.location.assign(authorizeUrl) })
        return
      }
      const data = new FormData(event.currentTarget)
      const label = String(data.get('label')).trim()
      if (!label) { action.setMessage('Enter a connection name.'); return }
      const secretValue = secret.current?.value.trim() || undefined
      if (!connection && auth === 'SERVER_API_KEY' && !secretValue) {
        action.setMessage('Enter an API key.')
        return
      }
      if (needsRunner && !online.some((runner) => runner.id === runnerId)) {
        action.setMessage('Select an online runner that supports this connection.')
        return
      }
      const input = { label, provider, authKind: auth, secretValue, runnerId: needsRunner ? runnerId : undefined }
      if (secret.current) secret.current.value = ''
      void action.run(() => {
        if (connection) return updateConnection(token, connection.id, {
          label, secretValue, health: data.has('disabled') ? 'DISABLED' : connection.health === 'DISABLED' ? 'UNVERIFIED' : undefined,
        })
        if (shared && secretValue) return createCompanyConnection(token, companyId, { label, provider, authKind: 'SERVER_API_KEY', secretValue })
        return createMyConnection(token, { ...input, isDefault: data.has('isDefault') })
      }, onSaved)
    }}>
      {!localInlineSignIn && <label>Connection name<input name="label" required={!localInlineSignIn} maxLength={120}
        defaultValue={connection?.label ?? (cloudOAuth ? 'ChatGPT subscription' : '')} /></label>}
      {!connection && <>
        {!shared && <label>Connection type<select value={auth} onChange={(event) => {
          const selected = event.target.value as ConnectionAuthKind
          setAuth(selected)
          setRunnerId('')
          setUseRemoteRunner(false)
          if (selected === 'LOCAL_CHATGPT_SUBSCRIPTION' || selected === 'CLOUD_SIWC_OAUTH') setProvider('OPENAI')
          if (selected === 'LOCAL_CLAUDE_SUBSCRIPTION') setProvider('ANTHROPIC')
          if (selected === 'LOCAL_ANTIGRAVITY_SUBSCRIPTION') setProvider('GEMINI')
        }}>
          <option value="SERVER_API_KEY">Server API key</option>
          {capabilities.cloudChatGptOAuthAvailable && <option value="CLOUD_SIWC_OAUTH">Cloud ChatGPT subscription</option>}
          <option value="LOCAL_CHATGPT_SUBSCRIPTION">Local ChatGPT subscription</option>
          <option value="LOCAL_CLAUDE_SUBSCRIPTION">Local Claude subscription</option>
          <option value="LOCAL_ANTIGRAVITY_SUBSCRIPTION">Local Antigravity subscription</option>
          <option value="LOCAL_API_KEY">Local API key</option>
        </select></label>}
        {shared && <p className="work-meta">Personal subscriptions can only be used by their owner. Add a company API key for shared agent pools.</p>}
        {!localInlineSignIn && <label>Provider<select value={provider} disabled={auth === 'LOCAL_CHATGPT_SUBSCRIPTION' || auth === 'CLOUD_SIWC_OAUTH' || auth === 'LOCAL_CLAUDE_SUBSCRIPTION' || auth === 'LOCAL_ANTIGRAVITY_SUBSCRIPTION'} onChange={(event) => {
          setProvider(event.target.value as ProviderKind)
          setRunnerId('')
        }}>
          {keyProviders.map((value) => <option key={value} value={value}>{providerLabels[value]}</option>)}
        </select></label>}
      </>}
      {auth === 'SERVER_API_KEY' && <label>{connection ? 'New API key' : 'API key'}
        <input ref={secret} type="password" autoComplete="new-password" required={!connection} />
        {connection?.maskedKeyLast4 && <span className="work-meta">Key ending in ••••{connection.maskedKeyLast4}</span>}
      </label>}
      {cloudOAuth && <p className="work-meta">You will be redirected to OpenAI to sign in with your ChatGPT subscription and return automatically.</p>}
      {localDeviceSignIn && <div className="work-stack">
        <p>Sign in with your ChatGPT subscription directly in the browser. No terminal commands or separate helper app needed.</p>
        {!capabilities.localCodexCliAvailable && <p className="work-warning" role="status">
          OpenAI Codex CLI and Python 3 are required on this machine for local ChatGPT sign-in.
        </p>}
        <div className="work-actions">
          <button className="primary-button" type="button" disabled={!capabilities.localCodexCliAvailable}
            onClick={() => onConnectChatGpt('local')}>Sign in with ChatGPT</button>
        </div>
      </div>}
      {localCliChoice && <div className="work-stack">
        <p>Sign in with your {localCliChoice === 'claude' ? 'Claude' : 'Google Antigravity'} subscription on this machine. No terminal commands required.</p>
        {!(localCliChoice === 'claude' ? capabilities.localClaudeCliAvailable : capabilities.localAntigravityCliAvailable) && (
          <p className="work-warning" role="status">
            {localCliChoice === 'claude' ? 'Claude Code CLI' : 'Antigravity CLI'} and Python 3 are required on this machine for local sign-in.
          </p>
        )}
        <div className="work-actions">
          <button className="primary-button" type="button"
            disabled={!(localCliChoice === 'claude' ? capabilities.localClaudeCliAvailable : capabilities.localAntigravityCliAvailable)}
            onClick={() => onConnectLocalCli(localCliChoice)}>
            {localCliChoice === 'claude' ? 'Sign in with Claude' : 'Sign in with Antigravity'}
          </button>
        </div>
      </div>}
      {localInlineSignIn && <div><button className="action-button" type="button" onClick={() => setUseRemoteRunner(true)}>
        Use a paired remote runner instead
      </button></div>}
      {needsRunner && <>
        {runners.state.status === 'loading' && <p role="status">Checking local runners…</p>}
        {runners.state.status === 'error' && <LoadError error={runners.state.error} onRetry={runners.reload} />}
        {runners.state.status === 'ready' && (online.length
          ? <label>Local runner<select required value={runnerId} onChange={(event) => setRunnerId(event.target.value)}>
            <option value="">Select a runner</option>
            {online.map((runner) => <option key={runner.id} value={runner.id}>{runner.name}</option>)}
          </select></label>
          : <div className="work-warning"><p>{auth === 'LOCAL_CHATGPT_SUBSCRIPTION'
            ? 'No online runner with ChatGPT sign-in detected. Pair a runner in Settings → Runners.'
            : `Pair or start a local runner with ${providerLabels[provider]} available.`}</p>
            <button className="action-button" type="button" onClick={() => setPairing(true)}>Pair local runner</button></div>)}
        {browserSignInAvailable && useRemoteRunner && (
          <button type="button" className="text-button" onClick={() => setUseRemoteRunner(false)}>
            Back to sign-in on this device
          </button>
        )}
      </>}
      {!localInlineSignIn && (connection
        ? <label className="work-check"><input type="checkbox" name="disabled" defaultChecked={connection.health === 'DISABLED'} />Disable connection</label>
        : <label className="work-check"><input type="checkbox" name="isDefault" defaultChecked={cloudOAuth} />Use as my default connection</label>)}
      <ActionError message={action.message} />
      {!localInlineSignIn && <div className="work-actions"><button className="primary-button" disabled={action.busy || (needsRunner && !online.some((runner) => runner.id === runnerId))}>
        {connection ? 'Save connection' : cloudOAuth ? 'Continue to ChatGPT' : 'Add connection'}
      </button></div>}
    </form>
    {pairing && <PairRunnerDialog chatgpt={auth === 'LOCAL_CHATGPT_SUBSCRIPTION'} token={token} companyId={companyId} onClose={() => setPairing(false)}
      onPaired={(runner) => { setPairing(false); setRunnerId(runner.id); runners.reload() }} />}
  </Dialog>
}

export function ConnectChatGptDialog({ token, onClose, onConnected }: {
  token: string; onClose: () => void; onConnected: (connection: AiConnection) => void
}) {
  const [attempt, setAttempt] = useState<LocalChatGptAttempt>()
  const [startError, setStartError] = useState('')
  const [label, setLabel] = useState('ChatGPT subscription')
  const [isDefault, setIsDefault] = useState(true)
  const [copyStatus, setCopyStatus] = useState('')
  const [sessionKey, setSessionKey] = useState(0)
  const attemptRef = useRef<string | undefined>(undefined)
  const completedRef = useRef(false)
  const action = useAction()

  useEffect(() => {
    const controller = new AbortController()
    completedRef.current = false
    setStartError('')
    setAttempt(undefined)
    setCopyStatus('')

    async function begin() {
      try {
        const started = await startLocalChatGptLogin(token)
        if (controller.signal.aborted) {
          void cancelLocalChatGptAttempt(token, started.attemptId).catch(() => {})
          return
        }
        attemptRef.current = started.attemptId
        setAttempt(started)
      } catch (error) {
        if (!controller.signal.aborted) setStartError(errorMessage(error))
      }
    }

    void begin()
    return () => {
      controller.abort()
      const activeId = attemptRef.current
      attemptRef.current = undefined
      if (activeId && !completedRef.current) {
        void cancelLocalChatGptAttempt(token, activeId).catch(() => {})
      }
    }
  }, [token, sessionKey])

  const attemptId = attempt?.attemptId
  const status = attempt?.status
  const shouldPoll = Boolean(attemptId) && (status === 'STARTING' || status === 'SIGN_IN_REQUIRED')

  useEffect(() => {
    if (!attemptId || !shouldPoll) return
    const controller = new AbortController()
    let timer: number | undefined

    async function check() {
      if (controller.signal.aborted) return
      try {
        const next = await fetchLocalChatGptAttempt(token, attemptId!, controller.signal)
        if (controller.signal.aborted) return
        setAttempt(next)
        if (next.status === 'STARTING' || next.status === 'SIGN_IN_REQUIRED') {
          timer = window.setTimeout(check, 2500)
        }
      } catch {
        if (!controller.signal.aborted) timer = window.setTimeout(check, 2500)
      }
    }

    function onFocus() {
      if (document.visibilityState !== 'hidden') {
        window.clearTimeout(timer)
        void check()
      }
    }

    timer = window.setTimeout(check, 2500)
    window.addEventListener('focus', onFocus)
    document.addEventListener('visibilitychange', onFocus)
    return () => {
      controller.abort()
      window.clearTimeout(timer)
      window.removeEventListener('focus', onFocus)
      document.removeEventListener('visibilitychange', onFocus)
    }
  }, [attemptId, shouldPoll, token])

  return <Dialog title="Connect ChatGPT" onClose={onClose}>
    <div className="work-stack">
      {startError && <>
        <p className="feedback" role="alert">{startError}</p>
        <div className="work-actions">
          <button type="button" className="action-button" onClick={() => setSessionKey((v) => v + 1)}>Try again</button>
        </div>
      </>}
      {!startError && !attempt && <p role="status">Preparing OpenAI sign-in…</p>}
      {attempt && attempt.status === 'STARTING' && <p role="status">Waiting for OpenAI sign-in code…</p>}
      {attempt && attempt.status === 'SIGN_IN_REQUIRED' && <>
        <p>Sign in with your ChatGPT account on OpenAI using this one-time code. When you finish, return here — Shiftwork checks automatically.</p>
        {attempt.userCode && <div className="work-stack">
          <p className="mono work-code">{attempt.userCode}</p>
          <div className="work-actions">
            {attempt.verificationUrl && (
              <a className="primary-button" href={attempt.verificationUrl} target="_blank" rel="noopener noreferrer">
                Open OpenAI sign-in
              </a>
            )}
            <button type="button" className="action-button" onClick={async () => {
              setCopyStatus(await copyText(attempt.userCode!, null) ? 'Code copied' : 'Copy the code shown above.')
            }}>Copy code</button>
            {copyStatus && <span role="status" className="work-meta">{copyStatus}</span>}
          </div>
        </div>}
        <p className="work-meta" role="status">Waiting for ChatGPT sign-in…</p>
      </>}
      {attempt && attempt.status === 'READY' && <form className="work-form" onSubmit={(event) => {
        event.preventDefault()
        if (!label.trim()) { action.setMessage('Enter a connection name.'); return }
        void action.run(async () => {
          const saved = await completeLocalChatGptLogin(token, attempt.attemptId, { label: label.trim(), isDefault })
          completedRef.current = true
          return saved
        }, onConnected)
      }}>
        <p className="feedback feedback--success" role="status">ChatGPT sign-in verified.</p>
        <label>Connection name<input required maxLength={120} value={label} onChange={(e) => setLabel(e.target.value)} /></label>
        <label className="work-check"><input type="checkbox" checked={isDefault} onChange={(e) => setIsDefault(e.target.checked)} />Use as my default connection</label>
        <ActionError message={action.message} />
        <div className="work-actions">
          <button className="primary-button" disabled={action.busy}>Save ChatGPT connection</button>
        </div>
      </form>}
      {attempt && (attempt.status === 'FAILED' || attempt.status === 'EXPIRED') && <>
        <p className="work-warning" role="alert">{attempt.errorMessage || 'ChatGPT sign-in expired or did not complete.'}</p>
        <div className="work-actions">
          <button type="button" className="action-button" onClick={() => setSessionKey((v) => v + 1)}>Try again</button>
        </div>
      </>}
    </div>
  </Dialog>
}

function CloudChatGptDialog({ token, companyId, onClose }: { token: string; companyId: string; onClose: () => void }) {
  const [label, setLabel] = useState('ChatGPT subscription')
  const [isDefault, setIsDefault] = useState(true)
  const action = useAction()
  return <Dialog title="Connect ChatGPT" onClose={onClose}>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      if (!label.trim()) { action.setMessage('Enter a connection name.'); return }
      void action.run(() => startSiwcOAuth(token, {
        companyId, label: label.trim(), isDefault, returnOrigin: window.location.origin,
      }), ({ authorizeUrl }) => { window.location.assign(authorizeUrl) })
    }}>
      <p>Sign in with your OpenAI ChatGPT subscription. You will be redirected to OpenAI and returned automatically.</p>
      <label>Connection name<input required maxLength={120} value={label} onChange={(e) => setLabel(e.target.value)} /></label>
      <label className="work-check"><input type="checkbox" checked={isDefault} onChange={(e) => setIsDefault(e.target.checked)} />Use as my default connection</label>
      <ActionError message={action.message} />
      <div className="work-actions">
        <button className="primary-button" disabled={action.busy}>Continue to ChatGPT</button>
      </div>
    </form>
  </Dialog>
}

const cliDialogCopy: Record<LocalSubscriptionProvider, {
  title: string
  defaultLabel: string
  preparingText: string
  signInLinkText: string
  instructions: string
  codeLabel: string
  codePlaceholder: string
  saveLabel: string
}> = {
  claude: {
    title: 'Connect Claude',
    defaultLabel: 'Claude subscription',
    preparingText: 'Preparing Anthropic sign-in…',
    signInLinkText: 'Open Anthropic sign-in',
    instructions: '1. Sign in with your Claude account in the new tab. 2. Copy the code shown by Anthropic and paste it below.',
    codeLabel: 'Authorization code',
    codePlaceholder: 'Paste the code shown after signing in',
    saveLabel: 'Save Claude connection',
  },
  antigravity: {
    title: 'Connect Antigravity',
    defaultLabel: 'Antigravity subscription',
    preparingText: 'Preparing Google Antigravity sign-in…',
    signInLinkText: 'Open Google sign-in',
    instructions: '1. Sign in with your Google account in the new tab. 2. Copy the authorization code (or the full redirect URL) and paste it below.',
    codeLabel: 'Authorization code or redirect URL',
    codePlaceholder: 'Paste the code or full redirect URL',
    saveLabel: 'Save Antigravity connection',
  },
}

export function ConnectLocalCliDialog({ token, provider, onClose, onConnected }: {
  token: string
  provider: LocalSubscriptionProvider
  onClose: () => void
  onConnected: (connection: AiConnection) => void
}) {
  const copy = cliDialogCopy[provider]
  const [attempt, setAttempt] = useState<LocalSubscriptionAttempt>()
  const [startError, setStartError] = useState('')
  const [code, setCode] = useState('')
  const [label, setLabel] = useState(copy.defaultLabel)
  const [isDefault, setIsDefault] = useState(true)
  const [sessionKey, setSessionKey] = useState(0)
  const attemptRef = useRef<string | undefined>(undefined)
  const completedRef = useRef(false)
  const action = useAction()

  useEffect(() => {
    const controller = new AbortController()
    completedRef.current = false
    setStartError('')
    setAttempt(undefined)
    setCode('')

    async function begin() {
      try {
        const started = await startLocalSubscriptionLogin(token, provider)
        if (controller.signal.aborted) {
          void cancelLocalSubscriptionAttempt(token, provider, started.attemptId).catch(() => {})
          return
        }
        attemptRef.current = started.attemptId
        setAttempt(started)
      } catch (error) {
        if (!controller.signal.aborted) setStartError(errorMessage(error))
      }
    }

    void begin()
    return () => {
      controller.abort()
      const activeId = attemptRef.current
      attemptRef.current = undefined
      if (activeId && !completedRef.current) {
        void cancelLocalSubscriptionAttempt(token, provider, activeId).catch(() => {})
      }
    }
  }, [token, provider, sessionKey])

  const attemptId = attempt?.attemptId
  const status = attempt?.status
  const shouldPoll = Boolean(attemptId) && (status === 'STARTING' || status === 'SIGN_IN_REQUIRED')

  useEffect(() => {
    if (!attemptId || !shouldPoll) return
    const controller = new AbortController()
    let timer: number | undefined

    async function check() {
      if (controller.signal.aborted) return
      try {
        const next = await fetchLocalSubscriptionAttempt(token, provider, attemptId!, controller.signal)
        if (controller.signal.aborted) return
        setAttempt(next)
        if (next.status === 'STARTING' || next.status === 'SIGN_IN_REQUIRED') {
          timer = window.setTimeout(check, 2000)
        }
      } catch {
        if (!controller.signal.aborted) timer = window.setTimeout(check, 2000)
      }
    }

    timer = window.setTimeout(check, 2000)
    return () => {
      controller.abort()
      window.clearTimeout(timer)
    }
  }, [attemptId, shouldPoll, token, provider])

  return <Dialog title={copy.title} onClose={onClose}>
    <div className="work-stack">
      {startError && <>
        <p className="feedback" role="alert">{startError}</p>
        <div className="work-actions">
          <button type="button" className="action-button" onClick={() => setSessionKey((v) => v + 1)}>Try again</button>
        </div>
      </>}
      {!startError && (!attempt || attempt.status === 'STARTING') && <p role="status">{copy.preparingText}</p>}
      {attempt && attempt.status === 'SIGN_IN_REQUIRED' && <>
        <p>{copy.instructions}</p>
        {attempt.authorizeUrl && <div className="work-actions">
          <a className="primary-button" href={attempt.authorizeUrl} target="_blank" rel="noopener noreferrer">
            {copy.signInLinkText}
          </a>
        </div>}
        <form className="work-form" onSubmit={(event) => {
          event.preventDefault()
          if (!code.trim()) { action.setMessage('Paste the authorization code first.'); return }
          void action.run(async () => {
            const next = await submitLocalSubscriptionCode(token, provider, attempt.attemptId, code.trim())
            setAttempt(next)
            return next
          })
        }}>
          <label>{copy.codeLabel}
            <input required value={code} placeholder={copy.codePlaceholder} onChange={(e) => setCode(e.target.value)} />
          </label>
          <ActionError message={action.message} />
          <div className="work-actions">
            <button className="action-button" disabled={action.busy}>Verify sign-in</button>
          </div>
        </form>
      </>}
      {attempt && attempt.status === 'READY' && <form className="work-form" onSubmit={(event) => {
        event.preventDefault()
        if (!label.trim()) { action.setMessage('Enter a connection name.'); return }
        void action.run(async () => {
          const saved = await completeLocalSubscriptionLogin(token, provider, attempt.attemptId, { label: label.trim(), isDefault })
          completedRef.current = true
          return saved
        }, onConnected)
      }}>
        <p className="feedback feedback--success" role="status">Sign-in verified.</p>
        <label>Connection name<input required maxLength={120} value={label} onChange={(e) => setLabel(e.target.value)} /></label>
        <label className="work-check"><input type="checkbox" checked={isDefault} onChange={(e) => setIsDefault(e.target.checked)} />Use as my default connection</label>
        <ActionError message={action.message} />
        <div className="work-actions">
          <button className="primary-button" disabled={action.busy}>{copy.saveLabel}</button>
        </div>
      </form>}
      {attempt && (attempt.status === 'FAILED' || attempt.status === 'EXPIRED') && <>
        <p className="work-warning" role="alert">{attempt.errorMessage || 'Sign-in expired or did not complete.'}</p>
        <div className="work-actions">
          <button type="button" className="action-button" onClick={() => setSessionKey((v) => v + 1)}>Try again</button>
        </div>
      </>}
    </div>
  </Dialog>
}

export function RunnersSettings({ token, companyId }: { token: string; companyId: string }) {
  const runners = useResource(useCallback((signal) => fetchRunners(token, companyId, signal), [token, companyId]))
  const [pairing, setPairing] = useState(false)
  const [remove, setRemove] = useState<LocalRunner>()
  const action = useAction()

  return <section className="work-panel work-stack">
    <div className="work-heading"><h2>Local runners</h2><button className="primary-button" type="button" onClick={() => setPairing(true)}>Pair local runner</button></div>
    {runners.state.status === 'loading' && <p role="status">Loading local runners…</p>}
    {runners.state.status === 'error' && <LoadError error={runners.state.error} onRetry={runners.reload} />}
    {runners.state.status === 'ready' && (runners.state.data.length ? <>
      <div><button className="action-button" type="button" onClick={runners.reload}>Refresh runners</button></div>
      <ul className="work-list">{runners.state.data.map((runner) => <li key={runner.id} className="work-row">
        <div><h3>{runner.name}</h3>
          <p className="work-meta">{[runner.hostname, runner.osLabel, runner.cliVersion].filter(Boolean).join(' · ')}</p>
          <p className="work-meta">{runner.lastHeartbeatAt ? `Last heartbeat ${codeDate(runner.lastHeartbeatAt)}` : 'Waiting for first heartbeat'}</p>
          <p>{runner.detectedProviders.map((provider) => providerLabels[provider]).join(', ')}</p></div>
        <div className="work-actions"><Badge value={labelFor(runner.status)} tone={runner.status === 'ONLINE' ? 'success' : 'warning'} />
          <button className="action-button" type="button" onClick={() => { action.setMessage(''); setRemove(runner) }}>Unpair runner</button></div>
      </li>)}</ul>
    </> : <p className="work-meta">No local runners paired.</p>)}
    {pairing && <PairRunnerDialog token={token} companyId={companyId} onClose={() => setPairing(false)}
      onPaired={() => { setPairing(false); runners.reload() }} />}
    {remove && <Dialog title="Unpair runner" onClose={() => setRemove(undefined)}>
      <div className="work-stack"><p>Unpair {remove.name}? Any runs still using it may fail.</p>
        <ActionError message={action.message} />
        <div className="work-actions"><button className="primary-button" type="button" disabled={action.busy}
          onClick={() => void action.run(() => deleteRunner(token, remove.id), () => { setRemove(undefined); runners.reload() })}>Unpair runner</button></div>
      </div>
    </Dialog>}
  </section>
}

export function PairRunnerDialog({ token, companyId, onClose, onPaired, chatgpt = false }: {
  token: string; companyId: string; onClose: () => void; onPaired: (runner: LocalRunner) => void; chatgpt?: boolean
}) {
  const [pair, setPair] = useState<PairingCodeResponse>()
  const [runner, setRunner] = useState<LocalRunner>()
  const [label, setLabel] = useState('')
  const [waitingForSignIn, setWaitingForSignIn] = useState(false)
  const [remaining, setRemaining] = useState(0)
  const [pollError, setPollError] = useState('')
  const [copyStatus, setCopyStatus] = useState('')
  const action = useAction()

  useEffect(() => {
    if (!pair) return
    const controller = new AbortController()
    const expiresAt = Date.parse(pair.expiresAt)
    let pollTimer: number | undefined

    function tick() {
      const seconds = Math.max(0, Math.ceil((expiresAt - Date.now()) / 1000))
      setRemaining(seconds)
      if (seconds === 0) controller.abort()
    }

    async function poll() {
      if (controller.signal.aborted) return
      try {
        const status = await fetchRunnerPairingStatus(token, pair!.pairingCodeId, controller.signal)
        if (controller.signal.aborted) return
        setPollError('')
        if (status.status === 'PAIRED' && status.runner.status === 'ONLINE') {
          if (chatgpt && !status.runner.supportedAuthKinds.includes('LOCAL_CHATGPT_SUBSCRIPTION')) {
            setWaitingForSignIn(true)
            pollTimer = window.setTimeout(poll, 3000)
            return
          }
          setRunner(status.runner)
          window.clearInterval(clock)
          return
        }
        if (status.status === 'EXPIRED') {
          setRemaining(0)
          controller.abort()
          window.clearInterval(clock)
          return
        }
      } catch (error) {
        if (controller.signal.aborted) return
        setPollError(errorMessage(error))
      }
      pollTimer = window.setTimeout(poll, 3000)
    }

    const clock = window.setInterval(tick, 1000)
    tick()
    pollTimer = window.setTimeout(poll, 3000)
    return () => { controller.abort(); window.clearInterval(clock); window.clearTimeout(pollTimer) }
  }, [pair, token, chatgpt])

  function generate() {
    if (!label.trim()) { action.setMessage('Enter a runner name.'); return }
    void action.run(() => createRunnerPairingCode(token, { companyId, runnerLabel: label.trim() }), (created) => {
      setRunner(undefined)
      setWaitingForSignIn(false)
      setPollError('')
      setCopyStatus('')
      setRemaining(Math.max(0, Math.ceil((Date.parse(created.expiresAt) - Date.now()) / 1000)))
      setPair(created)
    })
  }

  return <Dialog title={chatgpt ? 'Set up ChatGPT' : 'Pair local runner'} onClose={onClose}>
    <div className="work-stack">
      {!pair && <form className="work-form" onSubmit={(event) => { event.preventDefault(); generate() }}>
        <label>Runner name<input required maxLength={120} value={label} onChange={(event) => setLabel(event.target.value)} /></label>
        <div className="work-actions"><button className="primary-button" disabled={action.busy}>Generate pairing code</button></div>
      </form>}
      {runner ? <>
        <p role="status">{runner.name} is online.</p>
        {chatgpt && <p>ChatGPT sign-in is ready. Continue to save this connection.</p>}
        <p>Detected providers {runner.detectedProviders.map((provider) => providerLabels[provider]).join(', ') || 'None'}</p>
        <div><button className="primary-button" type="button" onClick={() => onPaired(runner)}>{chatgpt ? 'Continue' : 'Done'}</button></div>
      </> : pair && <>
        {remaining ? <>
          {chatgpt
            ? <p>Open the Shiftwork Helper app on your Mac, paste this pairing code, and sign in with ChatGPT.</p>
            : <p>Paste this pairing code into your local Shiftwork runner to connect this device.</p>}
          {waitingForSignIn && <p role="status">Device paired. Waiting for ChatGPT sign-in.</p>}
          <p className="mono work-code">{pair.pairingCode}</p>
          <div className="work-actions">
            <button className="action-button" type="button" onClick={async () => {
              setCopyStatus(await copyText(pair.pairingCode, null) ? 'Code copied' : 'Copy the code shown above.')
            }}>Copy code</button>
            {copyStatus && <span role="status" className="work-meta">{copyStatus}</span>}
          </div>
          <p className="work-meta">Expires in {Math.floor(remaining / 60)}:{String(remaining % 60).padStart(2, '0')}</p>
          {pollError && <p role="alert">{pollError}</p>}
        </> : <p className="work-warning" role="status">Pairing code expired.</p>}
        <div><button type="button" className="action-button" disabled={action.busy} onClick={generate}>Generate new code</button></div>
      </>}
      <ActionError message={action.message} />
    </div>
  </Dialog>
}
