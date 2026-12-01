import { act, fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { ConnectionsSettings, PairRunnerDialog } from './ConnectionSettings'

const runner = { id: 'runner', name: 'Test laptop', status: 'ONLINE', detectedProviders: ['OPENAI'] }
const createResponse = (expiresAt: string) => Response.json({
  pairingCodeId: 'pair-id', pairingCode: 'swp_example', cliCommand: 'shiftwork-runner pair', expiresAt,
})

it('limits company connections to API keys and clears the full secret after saving', async () => {
  const user = userEvent.setup()
  const key = 'fixture-secret-4a9f'
  const card = { id: 'connection', label: 'Company key', authKind: 'SERVER_API_KEY',
    health: 'HEALTHY', provider: 'OPENAI', capabilities: {}, maskedKeyLast4: '4a9f' }
  let stored = false
  const request = vi.mocked(fetch).mockImplementation(async (path, init) => {
    if (init?.method === 'POST') {
      expect(JSON.parse(String(init.body))).toMatchObject({
        scope: 'COMPANY_SHARED_ORG_API', authKind: 'SERVER_API_KEY', secretValue: key,
      })
      stored = true
      return Response.json(card, { status: 201 })
    }
    return Response.json(stored && path === '/api/companies/company/connections' ? [card] : [])
  })
  render(<ConnectionsSettings token="fixture" companyId="company" />)
  await user.click(screen.getByRole('button', { name: 'Add company API key' }))
  const dialog = screen.getByRole('dialog')
  expect(within(dialog).getByText(/Personal subscriptions can only be used by their owner/)).toBeVisible()
  expect(within(dialog).queryByRole('combobox', { name: 'Connection type' })).toBeNull()
  await user.type(within(dialog).getByLabelText('Connection name'), 'Company key')
  await user.type(within(dialog).getByLabelText('API key', { exact: true }), key)
  await user.click(within(dialog).getByRole('button', { name: 'Add connection' }))
  expect(await screen.findByText('Key ending in ••••4a9f')).toBeVisible()
  expect(screen.queryByDisplayValue(key)).toBeNull()
  expect(request.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(1)
  await user.click(screen.getByRole('button', { name: 'Rotate key' }))
  expect(within(screen.getByRole('dialog')).getByLabelText(/New API key/)).toHaveValue('')
})

it('checks the issued pairing code and confirms only when its runner is online', async () => {
  vi.useFakeTimers()
  const ready = vi.fn()
  const request = vi.mocked(fetch).mockImplementation(async (path) => {
    if (path === '/api/runners/pairing-codes') return createResponse(new Date(Date.now() + 120000).toISOString())
    if (path === '/api/runners/pairing-codes/pair-id') return Response.json({ status: 'PAIRED', runner })
    throw new Error('Unknown pairing path')
  })
  render(<PairRunnerDialog token="fixture" companyId="company" onClose={() => {}} onPaired={ready} />)
  fireEvent.change(screen.getByLabelText('Runner name'), { target: { value: 'Test laptop' } })
  await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Generate pairing code' })) })
  await act(async () => { await vi.advanceTimersByTimeAsync(3000) })
  expect(screen.getByText('Test laptop is online.')).toBeVisible()
  fireEvent.click(screen.getByRole('button', { name: 'Done' }))
  expect(ready).toHaveBeenCalledWith(runner)
  expect(request).toHaveBeenCalledTimes(2)
})

it('stops checking an expired pairing code and lets the operator generate another', async () => {
  vi.useFakeTimers()
  const request = vi.mocked(fetch).mockImplementation(async () =>
    createResponse(new Date(Date.now() + 2000).toISOString()))
  render(<PairRunnerDialog token="fixture" companyId="company" onClose={() => {}} onPaired={() => {}} />)
  fireEvent.change(screen.getByLabelText('Runner name'), { target: { value: 'Test laptop' } })
  await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Generate pairing code' })) })
  await act(async () => { await vi.advanceTimersByTimeAsync(9000) })
  expect(screen.getByText('Pairing code expired.')).toBeVisible()
  expect(screen.getByRole('button', { name: 'Generate new code' })).toBeEnabled()
  expect(request).toHaveBeenCalledTimes(1)
})

it('waits for ChatGPT authentication after the exact device has paired', async () => {
  vi.useFakeTimers()
  const ready = vi.fn()
  let signedIn = false
  const authorizedRunner = { ...runner, supportedAuthKinds: ['LOCAL_CHATGPT_SUBSCRIPTION'] }
  vi.mocked(fetch).mockImplementation(async (path) => {
    if (path === '/api/runners/pairing-codes') return createResponse(new Date(Date.now() + 120000).toISOString())
    return Response.json({ status: 'PAIRED', runner: signedIn ? authorizedRunner : { ...runner, supportedAuthKinds: [] } })
  })
  render(<PairRunnerDialog chatgpt token="fixture" companyId="company" onClose={() => {}} onPaired={ready} />)
  fireEvent.change(screen.getByLabelText('Runner name'), { target: { value: 'Test laptop' } })
  await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Generate pairing code' })) })
  await act(async () => { await vi.advanceTimersByTimeAsync(3000) })
  expect(screen.getByText(/waiting for ChatGPT sign-in/i)).toBeVisible()
  expect(screen.queryByText('Developer pairing command')).toBeNull()
  expect(screen.queryByRole('button', { name: 'Continue' })).toBeNull()
  signedIn = true
  await act(async () => { await vi.advanceTimersByTimeAsync(3000) })
  fireEvent.click(screen.getByRole('button', { name: 'Continue' }))
  expect(ready).toHaveBeenCalledWith(authorizedRunner)
})

it('connects a local ChatGPT subscription in the browser via device-code sign-in without a helper app', async () => {
  vi.useFakeTimers()
  const attemptId = 'attempt-1'
  let ready = false
  let savedConnection: Record<string, unknown> | null = null
  const request = vi.mocked(fetch).mockImplementation(async (path, init) => {
    if (path === '/api/me/connections/capabilities') {
      return Response.json({ localChatGptLoginAvailable: true, localCodexCliAvailable: true, cloudChatGptOAuthAvailable: false })
    }
    if (path === '/api/me/connections' && (!init?.method || init.method === 'GET')) {
      return Response.json(savedConnection ? [savedConnection] : [])
    }
    if (path === '/api/companies/company/connections') return Response.json([])
    if (path === '/api/me/connections/local-chatgpt/start' && init?.method === 'POST') {
      return Response.json({
        attemptId,
        status: 'SIGN_IN_REQUIRED',
        verificationUrl: 'https://auth.openai.com/codex/device',
        userCode: 'ABCD-12345',
        expiresAt: new Date(Date.now() + 300000).toISOString(),
        errorMessage: null,
      })
    }
    if (path === `/api/me/connections/local-chatgpt/attempts/${attemptId}`) {
      return Response.json({
        attemptId,
        status: ready ? 'READY' : 'SIGN_IN_REQUIRED',
        verificationUrl: 'https://auth.openai.com/codex/device',
        userCode: 'ABCD-12345',
        expiresAt: new Date(Date.now() + 300000).toISOString(),
        errorMessage: null,
      })
    }
    if (path === `/api/me/connections/local-chatgpt/attempts/${attemptId}/complete` && init?.method === 'POST') {
      savedConnection = {
        id: 'conn-chatgpt', label: 'My ChatGPT', provider: 'OPENAI',
        authKind: 'LOCAL_CHATGPT_SUBSCRIPTION', scope: 'USER_PERSONAL', health: 'HEALTHY', capabilities: {},
      }
      return Response.json(savedConnection, { status: 201 })
    }
    throw new Error(`Unexpected request: ${path}`)
  })

  render(<ConnectionsSettings token="fixture" companyId="company" />)
  await act(async () => { await Promise.resolve(); await Promise.resolve() })
  await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Connect ChatGPT' })) })
  await act(async () => { await Promise.resolve(); await Promise.resolve() })

  const dialog = screen.getByRole('dialog')
  expect(within(dialog).getByText('ABCD-12345')).toBeVisible()
  expect(within(dialog).getByRole('link', { name: 'Open OpenAI sign-in' })).toHaveAttribute('href', 'https://auth.openai.com/codex/device')
  expect(within(dialog).queryByText(/Shiftwork Helper/i)).toBeNull()

  ready = true
  await act(async () => { await vi.advanceTimersByTimeAsync(2500) })
  const nameInput = within(dialog).getByLabelText('Connection name')
  fireEvent.change(nameInput, { target: { value: 'My ChatGPT' } })
  await act(async () => { fireEvent.click(within(dialog).getByRole('button', { name: 'Save ChatGPT connection' })) })
  await act(async () => { await Promise.resolve(); await Promise.resolve() })

  expect(screen.getByText('My ChatGPT')).toBeVisible()
  expect(request.mock.calls.some(([path]) => path === `/api/me/connections/local-chatgpt/attempts/${attemptId}/complete`)).toBe(true)
})

it('offers Cloud ChatGPT OAuth and sends the authenticated start request', async () => {
  const user = userEvent.setup()
  const request = vi.mocked(fetch).mockImplementation(async (path, init) => {
    if (path === '/api/me/connections/capabilities') {
      return Response.json({ localChatGptLoginAvailable: false, localCodexCliAvailable: false, cloudChatGptOAuthAvailable: true })
    }
    if (path === '/api/me/connections' || path === '/api/companies/company/connections') return Response.json([])
    if (path === '/api/companies/company/tools/gmail/available') return Response.json({ configured: false })
    if (path === '/api/companies/company/tools/connections') return Response.json([])
    if (path === '/api/me/connections/siwc/start' && init?.method === 'POST') {
      return Response.json({ detail: 'Cloud sign-in is unavailable.' }, { status: 503 })
    }
    throw new Error(`Unexpected request: ${path}`)
  })

  render(<ConnectionsSettings token="fixture" companyId="company" />)
  const connectButton = await screen.findByRole('button', { name: 'Connect ChatGPT' })
  expect(connectButton).toBeVisible()
  await user.click(connectButton)
  const dialog = within(screen.getByRole('dialog'))
  await user.click(dialog.getByRole('button', { name: 'Continue to ChatGPT' }))
  expect(await dialog.findByRole('alert')).toHaveTextContent('Cloud sign-in is unavailable.')
  expect(request).toHaveBeenCalledWith('/api/me/connections/siwc/start', expect.objectContaining({
    method: 'POST',
    headers: expect.objectContaining({ Authorization: 'Bearer fixture' }),
    body: JSON.stringify({ companyId: 'company', label: 'ChatGPT subscription', isDefault: true, returnOrigin: window.location.origin }),
  }))
})

it('renders a Cloud ChatGPT callback and exposes only the saved connection capabilities', async () => {
  window.history.replaceState({ from: 'settings' }, '', '/companies/company/settings/connections?siwc=connected&view=all#personal')
  vi.mocked(fetch).mockImplementation(async (path) => Response.json(path === '/api/me/connections' ? [{
    id: 'cloud', label: 'My ChatGPT', provider: 'OPENAI', authKind: 'CLOUD_SIWC_OAUTH', health: 'HEALTHY',
    capabilities: { requiresStoreFalse: true, supportsFileUpload: false },
  }] : []))
  render(<ConnectionsSettings token="fixture" companyId="company" />)
  expect(screen.getByText('ChatGPT subscription connected.')).toBeVisible()
  expect(await screen.findByText('Shiftwork disables OpenAI response storage for this connection.')).toBeVisible()
  expect(screen.getByText('File uploads are unavailable for this connection.')).toBeVisible()
  expect(window.location.search).toBe('?view=all')
  expect(window.location.hash).toBe('#personal')
  expect(window.history.state).toEqual({ from: 'settings' })
})

it('connects local Claude and Antigravity subscriptions via browser OAuth and code paste', async () => {
  const user = userEvent.setup()
  const saved: Array<Record<string, unknown>> = []
  vi.mocked(fetch).mockImplementation(async (path, init) => {
    if (path === '/api/me/connections/capabilities') {
      return Response.json({
        localChatGptLoginAvailable: true,
        localCodexCliAvailable: true,
        cloudChatGptOAuthAvailable: false,
        localClaudeLoginAvailable: true,
        localClaudeCliAvailable: true,
        localAntigravityLoginAvailable: true,
        localAntigravityCliAvailable: true,
      })
    }
    if (path === '/api/me/connections' && (!init?.method || init.method === 'GET')) return Response.json(saved)
    if (path === '/api/companies/company/connections') return Response.json([])
    if (path === '/api/me/connections/local-subscriptions/claude/start' && init?.method === 'POST') {
      return Response.json({
        attemptId: 'claude-1',
        status: 'SIGN_IN_REQUIRED',
        authorizeUrl: 'https://claude.com/cai/oauth/authorize?code=true',
        awaitingCode: true,
        expiresAt: new Date(Date.now() + 300000).toISOString(),
        errorMessage: null,
      })
    }
    if (path === '/api/me/connections/local-subscriptions/claude/attempts/claude-1/code' && init?.method === 'POST') {
      expect(JSON.parse(String(init.body))).toEqual({ code: 'paste-code-1' })
      return Response.json({
        attemptId: 'claude-1',
        status: 'READY',
        authorizeUrl: 'https://claude.com/cai/oauth/authorize?code=true',
        awaitingCode: false,
        expiresAt: new Date(Date.now() + 300000).toISOString(),
        errorMessage: null,
      })
    }
    if (path === '/api/me/connections/local-subscriptions/claude/attempts/claude-1/complete' && init?.method === 'POST') {
      const conn = {
        id: 'conn-claude', label: 'My Claude', provider: 'ANTHROPIC',
        authKind: 'LOCAL_CLAUDE_SUBSCRIPTION', scope: 'USER_PERSONAL', health: 'HEALTHY', capabilities: {},
      }
      saved.push(conn)
      return Response.json(conn, { status: 201 })
    }
    if (path === '/api/me/connections/local-subscriptions/antigravity/start' && init?.method === 'POST') {
      return Response.json({
        attemptId: 'agy-1',
        status: 'SIGN_IN_REQUIRED',
        authorizeUrl: 'https://accounts.google.com/o/oauth2/auth?state=1',
        awaitingCode: true,
        expiresAt: new Date(Date.now() + 300000).toISOString(),
        errorMessage: null,
      })
    }
    if (path === '/api/me/connections/local-subscriptions/antigravity/attempts/agy-1/code' && init?.method === 'POST') {
      return Response.json({
        attemptId: 'agy-1',
        status: 'READY',
        authorizeUrl: 'https://accounts.google.com/o/oauth2/auth?state=1',
        awaitingCode: false,
        expiresAt: new Date(Date.now() + 300000).toISOString(),
        errorMessage: null,
      })
    }
    if (path === '/api/me/connections/local-subscriptions/antigravity/attempts/agy-1/complete' && init?.method === 'POST') {
      const conn = {
        id: 'conn-agy', label: 'My Antigravity', provider: 'GEMINI',
        authKind: 'LOCAL_ANTIGRAVITY_SUBSCRIPTION', scope: 'USER_PERSONAL', health: 'HEALTHY', capabilities: {},
      }
      saved.push(conn)
      return Response.json(conn, { status: 201 })
    }
    throw new Error(`Unexpected request: ${path}`)
  })

  render(<ConnectionsSettings token="fixture" companyId="company" />)
  await user.click(await screen.findByRole('button', { name: 'Connect Claude' }))
  let dialog = screen.getByRole('dialog')
  expect(within(dialog).getByRole('link', { name: 'Open Anthropic sign-in' }))
    .toHaveAttribute('href', 'https://claude.com/cai/oauth/authorize?code=true')
  await user.type(within(dialog).getByLabelText('Authorization code'), 'paste-code-1')
  await user.click(within(dialog).getByRole('button', { name: 'Verify sign-in' }))
  const claudeName = await within(dialog).findByLabelText('Connection name')
  await user.clear(claudeName)
  await user.type(claudeName, 'My Claude')
  await user.click(within(dialog).getByRole('button', { name: 'Save Claude connection' }))
  expect(await screen.findByText('My Claude')).toBeVisible()

  await user.click(screen.getByRole('button', { name: 'Connect Antigravity' }))
  dialog = screen.getByRole('dialog')
  expect(within(dialog).getByRole('link', { name: 'Open Google sign-in' }))
    .toHaveAttribute('href', 'https://accounts.google.com/o/oauth2/auth?state=1')
  await user.type(within(dialog).getByLabelText('Authorization code or redirect URL'), 'https://antigravity.google/oauth-callback?code=abc')
  await user.click(within(dialog).getByRole('button', { name: 'Verify sign-in' }))
  const agyName = await within(dialog).findByLabelText('Connection name')
  await user.clear(agyName)
  await user.type(agyName, 'My Antigravity')
  await user.click(within(dialog).getByRole('button', { name: 'Save Antigravity connection' }))
  expect(await screen.findByText('My Antigravity')).toBeVisible()
})

it('reconnects the expired personal Cloud ChatGPT connection ID', async () => {
  const user = userEvent.setup()
  const authPath = '/run/credentials/provider/auth.json'
  const path = '/api/me/connections/pinned-cloud/siwc/reconnect'
  const request = vi.mocked(fetch).mockImplementation(async (url) => {
    if (url === '/api/me/connections/capabilities') return Response.json({ cloudChatGptOAuthAvailable: true })
    if (url === '/api/me/connections') return Response.json([{
      id: 'pinned-cloud', label: 'Pinned ChatGPT', provider: 'OPENAI', authKind: 'CLOUD_SIWC_OAUTH', health: 'NEEDS_REAUTH',
      capabilities: { requiresStoreFalse: true, supportsFileUpload: false },
    }])
    if (url === path) return Response.json({ message: `Could not open ${authPath}` }, { status: 503 })
    if (String(url).endsWith('/gmail/available')) return Response.json({ configured: false })
    return Response.json([])
  })
  render(<ConnectionsSettings token="fixture" companyId="company" />)
  await user.click(await screen.findByRole('button', { name: 'Reconnect' }))
  expect(await screen.findByRole('alert')).toHaveTextContent('Could not start ChatGPT sign-in. Try reconnecting again.')
  expect(screen.queryByText(authPath, { exact: false })).toBeNull()
  expect(request).toHaveBeenCalledWith(path, expect.objectContaining({
    method: 'POST', headers: expect.objectContaining({ Authorization: 'Bearer fixture' }),
    body: JSON.stringify({ companyId: 'company', returnOrigin: window.location.origin }),
  }))
  expect(request.mock.calls.some(([url]) => url === '/api/me/connections/siwc/start')).toBe(false)
})

it.each([
  ['LOCAL_CLAUDE_SUBSCRIPTION', 'ANTHROPIC'],
  ['LOCAL_ANTIGRAVITY_SUBSCRIPTION', 'GEMINI'],
])('connects a paired %s runner with browser sign-in disabled', async (authKind, provider) => {
  const paths = vi.mocked(fetch).mockImplementation(async (path, init) => {
    if (String(path).startsWith('/api/runners?')) return Response.json([
      { ...runner, detectedProviders: [provider], supportedAuthKinds: [authKind] },
      { ...runner, id: 'other', name: 'Incompatible laptop', supportedAuthKinds: [] },
    ])
    if (String(path).endsWith('/capabilities')) return Response.json({})
    if (init?.method === 'POST') return Response.json({}, { status: 201 })
    return Response.json([])
  })
  const user = userEvent.setup()
  render(<ConnectionsSettings token="fixture" companyId="company" />)
  await user.click(screen.getByRole('button', { name: 'Add personal connection' }))
  await user.selectOptions(screen.getByLabelText('Connection type'), authKind)
  await user.type(screen.getByLabelText('Connection name'), 'Paired subscription')
  await user.selectOptions(await screen.findByLabelText('Local runner'), 'runner')
  expect(screen.queryByRole('option', { name: 'Incompatible laptop' })).toBeNull()
  await user.click(screen.getByRole('button', { name: 'Add connection' }))
  const [path, init] = paths.mock.calls.find(([, init]) => init?.method === 'POST')!
  expect(path).toBe('/api/me/connections')
  expect(JSON.parse(String(init?.body))).toMatchObject({ authKind, provider, runnerId: 'runner', label: 'Paired subscription' })
})
