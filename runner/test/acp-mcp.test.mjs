import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, dirname, delimiter } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'
import test from 'node:test'
import { fileURLToPath } from 'node:url'
import { createMcpHandler } from '../src/shiftwork-mcp.mjs'
import { runAcpSession } from '../src/acp-host.mjs'
import { evaluatePermissionRequest } from '../src/acp-engines.mjs'
import { detectProviders } from '../src/providers.mjs'
import { prepareRunWorkspace } from '../src/workspace.mjs'

const here = dirname(fileURLToPath(import.meta.url))
const mcpEntry = join(here, '..', 'src', 'shiftwork-mcp.mjs')

test('shiftwork-mcp stdio JSON-RPC exposes tools and proxies capability-authenticated calls', async () => {
  const received = []
  const handler = createMcpHandler({
    origin: 'http://127.0.0.1:8080',
    token: 'cap-tok-123',
    fetchImpl: async (url, init) => {
      received.push({ url, headers: init.headers, body: JSON.parse(init.body) })
      return new Response(JSON.stringify({ ok: true, spillId: 'sp-1', content: 'line-1' }), { status: 200 })
    },
  })

  const initRes = await handler({ jsonrpc: '2.0', id: 1, method: 'initialize', params: {} })
  assert.equal(initRes.result.serverInfo.name, 'shiftwork-mcp')

  const listRes = await handler({ jsonrpc: '2.0', id: 2, method: 'tools/list' })
  const toolNames = listRes.result.tools.map(t => t.name)
  assert.deepEqual(toolNames, [
    'shiftwork_task_status',
    'shiftwork_create_subtask',
    'shiftwork_request_approval',
    'shiftwork_publish_artifact',
    'shiftwork_spill_read',
    'gmail_search_recent',
    'verify_web_preview',
    'shiftwork_sync_milestones',
    'shiftwork_memory_recall',
    'shiftwork_memory_write',
    'shiftwork_skill_save',
  ])

  const callRes = await handler({
    jsonrpc: '2.0',
    id: 3,
    method: 'tools/call',
    params: { name: 'shiftwork_spill_read', arguments: { spillId: 'sp-1', startLine: 10, limit: 20 } },
  })
  assert.equal(callRes.result.isError, false)
  assert.equal(received[0].url, 'http://127.0.0.1:8080/api/mcp/tools/spill-read')
  assert.equal(received[0].headers['X-Shiftwork-Capability-Token'], 'cap-tok-123')

  const denyHandler = createMcpHandler({ origin: 'http://127.0.0.1:8080', token: '' })
  const denied = await denyHandler({
    jsonrpc: '2.0',
    id: 4,
    method: 'tools/call',
    params: { name: 'gmail_search_recent', arguments: { query: 'invoice' } },
  })
  assert.equal(denied.result.isError, true)
  assert.match(denied.result.content[0].text, /INVALID_CAPABILITY_TOKEN/)
})

test('shiftwork-mcp CLI process handles initialize and tools/list over real stdio', async () => {
  const child = spawn(process.execPath, [mcpEntry], {
    env: { ...process.env, SHIFTWORK_API_URL: 'http://127.0.0.1:8080', SHIFTWORK_MCP_TOKEN: 'tok-cli' },
    stdio: ['pipe', 'pipe', 'pipe'],
  })
  try {
    let stdout = ''
    child.stdout.on('data', chunk => { stdout += chunk.toString('utf8') })
    child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id: 10, method: 'initialize', params: {} }) + '\n')
    child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id: 11, method: 'tools/list' }) + '\n')
    child.stdin.end()
    const [code] = await once(child, 'exit')
    assert.equal(code, 0)
    const lines = stdout.trim().split('\n').map(l => JSON.parse(l))
    assert.equal(lines.length, 2)
    assert.equal(lines[1].result.tools.length, 11)
  } finally {
    child.kill()
  }
})

test('evaluatePermissionRequest blocks out-of-worktree escapes and escalates shell execution', () => {
  const worktree = '/tmp/shiftwork-worktree-123'
  assert.equal(
    evaluatePermissionRequest(worktree, { toolCall: { title: 'read_file', kind: 'read' }, path: 'src/index.ts' }).decision,
    'AUTO_ALLOW',
  )
  assert.equal(
    evaluatePermissionRequest(worktree, { toolCall: { title: 'read_file', kind: 'read' }, path: '../secret.txt' }).decision,
    'DENY_OUT_OF_WORKTREE',
  )
  assert.equal(
    evaluatePermissionRequest(worktree, { toolCall: { title: 'bash', kind: 'execute' }, command: 'npm test' }).decision,
    'ESCALATE_APPROVAL',
  )
})

test('runAcpSession handles lifecycle, large-output spill upload, permission escalation, resume, and PGID kill', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'sw-acp-test-'))
  try {
    const mockAgent = join(dir, 'mock-acp-agent.mjs')
    const pidFile = join(dir, 'grandchild.pid')
    writeFileSync(mockAgent, `
import { createInterface } from 'node:readline'
import { spawn } from 'node:child_process'
import { writeFileSync } from 'node:fs'

const rl = createInterface({ input: process.stdin, crlfDelay: Infinity })
const send = obj => process.stdout.write(JSON.stringify(obj) + '\\n')
let nextReqId = 900
const waiters = new Map()
const ask = (method, params) => new Promise(resolve => {
  const id = nextReqId++
  waiters.set(id, resolve)
  send({ jsonrpc: '2.0', id, method, params })
})

rl.on('line', async line => {
  if (!line.trim()) return
  const msg = JSON.parse(line)
  if (!msg.method && waiters.has(msg.id)) {
    const fn = waiters.get(msg.id)
    waiters.delete(msg.id)
    fn(msg.result)
    return
  }
  if (msg.method === 'initialize') {
    send({ jsonrpc: '2.0', id: msg.id, result: { protocolVersion: 1 } })
  } else if (msg.method === 'session/new') {
    send({ jsonrpc: '2.0', id: msg.id, result: { sessionId: 'sess-new-1' } })
  } else if (msg.method === 'session/resume') {
    send({ jsonrpc: '2.0', id: msg.id, result: { sessionId: msg.params.sessionId } })
  } else if (msg.method === 'session/prompt') {
    const promptText = JSON.stringify(msg.params.prompt || [])
    if (promptText.includes('HANG_TEST')) {
      const sleeper = spawn(process.execPath, ['-e', 'setInterval(() => {}, 1000)'], { stdio: 'ignore' })
      writeFileSync(${JSON.stringify(pidFile)}, String(sleeper.pid))
      return
    }
    send({
      jsonrpc: '2.0',
      method: 'session/update',
      params: { update: { sessionUpdate: 'tool_call_update', toolCallId: 'tc-1', title: 'cat huge.log', kind: 'execute', status: 'completed', content: [{ type: 'text', text: 'X'.repeat(6000) }] } },
    })
    const safePerm = await ask('session/request_permission', {
      sessionId: msg.params.sessionId,
      toolCall: { toolCallId: 'p-1', title: 'read_file', kind: 'read' },
      path: 'README.md',
      options: [{ optionId: 'allow-1', kind: 'allow_once' }, { optionId: 'deny-1', kind: 'reject_once' }],
    })
    const escapePerm = await ask('session/request_permission', {
      sessionId: msg.params.sessionId,
      toolCall: { toolCallId: 'p-2', title: 'read_file', kind: 'read' },
      path: '/etc/passwd',
      options: [{ optionId: 'allow-1', kind: 'allow_once' }, { optionId: 'deny-1', kind: 'reject_once' }],
    })
    const bashPerm = await ask('session/request_permission', {
      sessionId: msg.params.sessionId,
      toolCall: { toolCallId: 'p-3', title: 'bash', kind: 'execute' },
      command: 'echo ok',
      options: [{ optionId: 'allow-bash', kind: 'allow_once' }, { optionId: 'deny-bash', kind: 'reject_once' }],
    })
    send({
      jsonrpc: '2.0',
      method: 'session/update',
      params: {
        update: {
          sessionUpdate: 'agent_message_chunk',
          content: { type: 'text', text: safePerm.outcome.optionId + '|' + escapePerm.outcome.optionId + '|' + bashPerm.outcome.optionId + '\\n' },
        },
      },
    })
    send({
      jsonrpc: '2.0',
      id: msg.id,
      result: { stopReason: 'end_turn', usage: { inputTokens: 120, cachedInputTokens: 60, outputTokens: 25 } },
    })
  }
})
`)

    const events = []
    const spills = []
    let approvalPolls = 0
    const mockClient = {
      origin: 'http://127.0.0.1:8080',
      async post(path, body) {
        if (path.endsWith('/spills')) {
          const rec = { spillId: 'sp-uuid-1', byteSize: body.content.length, lineCount: 1, streamKind: body.streamKind, previewText: 'X...spilled' }
          spills.push(rec)
          return rec
        }
        if (path.endsWith('/approvals')) {
          return { id: 'apr-uuid-1', status: 'PENDING' }
        }
        return {}
      },
      async get(path) {
        if (path.endsWith('/approvals/apr-uuid-1')) {
          approvalPolls++
          return { id: 'apr-uuid-1', status: 'APPROVED', acpSelectedOptionId: 'allow-bash' }
        }
        return {}
      },
    }

    const res = await runAcpSession({
      runId: 'run-1',
      companyId: 'comp-1',
      provider: 'ANTHROPIC',
      authKind: 'LOCAL_CLAUDE_SUBSCRIPTION',
      compiledInstructions: 'System instructions prefix',
      title: 'Fix bug',
      promptBody: 'Check file',
      timeoutSec: 30,
      graceSec: 1,
      acp: { engineId: 'claude-agent-acp', mcpBridgeToken: 'mcp-tok', maxSpillInlineBytes: 4096 },
    }, new AbortController().signal, {
      cwd: dir,
      client: mockClient,
      commandOverride: [process.execPath, mockAgent],
      onEvent: ev => events.push(ev),
      approvalPollMs: 10,
    })

    assert.equal(res.outputText, 'allow-1|deny-1|allow-bash')
    assert.equal(res.usage.cachedInputTokens, 60)
    assert.equal(spills.length, 1)
    assert.equal(approvalPolls >= 1, true)
    const toolResult = events.find(e => e.eventType === 'tool_result' && JSON.parse(e.payloadJson).spillId === 'sp-uuid-1')
    assert.ok(toolResult)

    // Verify PGID subtree termination on abort
    const abortCtl = new AbortController()
    const runningHang = runAcpSession({
      runId: 'run-hang',
      companyId: 'comp-1',
      provider: 'OPENAI',
      authKind: 'LOCAL_API_KEY',
      title: 'HANG_TEST',
      timeoutSec: 30,
      graceSec: 1,
      acp: { engineId: 'codex-acp' },
    }, abortCtl.signal, {
      cwd: dir,
      commandOverride: [process.execPath, mockAgent],
    })
    for (let i = 0; i < 40; i++) {
      try {
        if (readFileSync(pidFile, 'utf8').trim()) break
      } catch {}
      await sleep(25)
    }
    const childPid = Number(readFileSync(pidFile, 'utf8').trim())
    assert.ok(childPid > 0)
    abortCtl.abort(new DOMException('Cancelled', 'AbortError'))
    await assert.rejects(runningHang)
    await sleep(300)
    let alive = true
    try { process.kill(childPid, 0) } catch { alive = false }
    assert.equal(alive, false, 'Grandchild process in detached PGID should be terminated')
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('evaluatePermissionRequest blocks file:// URI and key-alias escapes, .git internals, and missing paths', () => {
  const worktree = '/tmp/shiftwork-worktree-sec'
  assert.equal(
    evaluatePermissionRequest(worktree, { toolCall: { title: 'read_file', kind: 'read' }, file: '/etc/passwd' }).decision,
    'DENY_OUT_OF_WORKTREE',
  )
  assert.equal(
    evaluatePermissionRequest(worktree, { toolCall: { title: 'read_file', kind: 'read' }, uri: 'file:///etc/shadow' }).decision,
    'DENY_OUT_OF_WORKTREE',
  )
  assert.equal(
    evaluatePermissionRequest(worktree, { toolCall: { title: 'read_file', kind: 'read' }, path: 'foo/../.git/HEAD' }).decision,
    'ESCALATE_APPROVAL',
  )
  assert.equal(
    evaluatePermissionRequest(worktree, { toolCall: { title: 'read_file', kind: 'read' }, note: 'no path' }).decision,
    'ESCALATE_APPROVAL',
  )
  assert.equal(
    evaluatePermissionRequest(worktree, { toolCall: { title: 'edit_file', kind: 'edit' }, path: 'src/a.js' }, { allowWorkspaceWrite: false }).decision,
    'ESCALATE_APPROVAL',
  )
})

test('detectProviders probes Claude/Antigravity/engines and workspace auto-commits + exports Git bundle', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'sw-detect-ws-'))
  try {
    const claudeDir = join(dir, 'claude')
    const geminiDir = join(dir, 'gemini')
    const binDir = join(dir, 'bin')
    mkdirSync(claudeDir, { recursive: true })
    mkdirSync(geminiDir, { recursive: true })
    mkdirSync(binDir, { recursive: true })
    writeFileSync(join(claudeDir, '.credentials.json'), '{}')
    writeFileSync(join(geminiDir, 'oauth_creds.json'), '{}')
    const fakeAgentBin = join(binDir, 'claude-agent-acp')
    writeFileSync(fakeAgentBin, '#!/bin/sh\nexit 0\n')
    chmodSync(fakeAgentBin, 0o755)

    const detected = detectProviders({
      PATH: binDir,
      CLAUDE_CONFIG_DIR: claudeDir,
      GEMINI_CLI_HOME: geminiDir,
    }, () => ({ status: 1, stdout: '', stderr: '' }))
    assert.ok(detected.detectedProviders.includes('ANTHROPIC'))
    assert.ok(detected.supportedAuthKinds.includes('LOCAL_CLAUDE_SUBSCRIPTION'))
    assert.ok(detected.detectedProviders.includes('GEMINI'))
    assert.ok(detected.supportedAuthKinds.includes('LOCAL_ANTIGRAVITY_SUBSCRIPTION'))
    assert.ok(detected.engineIds.includes('claude-agent-acp'))

    const ws = await prepareRunWorkspace({
      companyId: '00000000-0000-0000-0000-000000000111',
      runId: '00000000-0000-0000-0000-000000000222',
      taskKey: 'SW-77',
      workspace: { baseBranch: 'main', runBranch: 'shiftwork/run/00000000-0000-0000-0000-000000000222' },
    }, { workspaceRoot: join(dir, 'ws') })
    writeFileSync(join(ws.workDir, 'feature.txt'), 'uncommitted change\n')
    writeFileSync(join(ws.workDir, '.env'), 'SECRET=should_not_commit\n')

    const outcome = await ws.inspectOutcome()
    assert.equal(outcome.hasChanges, true)
    assert.notEqual(outcome.headCommitSha, ws.baseCommitSha)
    assert.ok(outcome.commits.some(c => c.subject.includes('Shiftwork runner checkpoint')))
    const bundle = await ws.createRunBundle()
    assert.ok(Buffer.isBuffer(bundle) && bundle.length > 0)
    await ws.cleanup({ removeWorktree: true, preserveBranch: true })
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('runAcpSession uses correct sandbox signature, keeps completed status as RUNNING, and emits fallback tool_result on spill error', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'sw-acp-fallback-'))
  try {
    const mockAgent = join(dir, 'agent.mjs')
    writeFileSync(mockAgent, `
import { createInterface } from 'node:readline'
const rl = createInterface({ input: process.stdin, crlfDelay: Infinity })
const send = obj => process.stdout.write(JSON.stringify(obj) + '\\n')
rl.on('line', line => {
  const msg = JSON.parse(line)
  if (msg.method === 'initialize') return send({ jsonrpc: '2.0', id: msg.id, result: { protocolVersion: 1 } })
  if (msg.method === 'session/new') return send({ jsonrpc: '2.0', id: msg.id, result: { sessionId: 's1' } })
  if (msg.method === 'session/prompt') {
    send({ jsonrpc: '2.0', method: 'session/update', params: { update: {
      sessionUpdate: 'tool_call_update', toolCallId: 't1', title: 'cat huge', kind: 'read', status: 'completed',
      content: 'X'.repeat(6000)
    }}})
    send({ jsonrpc: '2.0', method: 'session/update', params: { update: {
      sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Done with ' + (process.env.CODEX_API_KEY || 'none') }
    }}})
    send({ jsonrpc: '2.0', id: msg.id, result: { stopReason: 'end_turn' } })
  }
})
`)
    const events = []
    const res = await runAcpSession({
      runId: 'r1',
      companyId: 'c1',
      provider: 'OPENAI',
      authKind: 'LOCAL_API_KEY',
      title: 'Test',
      acp: { engineId: 'codex-acp', maxSpillInlineBytes: 4096 },
    }, new AbortController().signal, {
      cwd: dir,
      env: { ...process.env, CODEX_API_KEY: 'sk-codex-secret-9999999999' },
      client: {
        origin: 'http://127.0.0.1:8080',
        async post(path) {
          if (path.endsWith('/spills')) throw new Error('Spill network down')
          return {}
        },
      },
      commandOverride: [process.execPath, mockAgent],
      onEvent: ev => events.push(ev),
    })
    assert.ok(res.outputText.includes('sk-codex-secret-9999999999'))
    const failedToolResult = events.find(e => e.eventType === 'tool_result')
    assert.ok(failedToolResult, 'Fallback tool_result must still be emitted when spill fails')
    assert.equal(JSON.parse(failedToolResult.payloadJson).stepStatus, 'FAILED')
    const completedStatus = events.filter(e => e.eventType === 'status').map(e => JSON.parse(e.payloadJson)).at(-1)
    assert.equal(completedStatus.status, 'RUNNING')
    assert.equal(completedStatus.runtimePhase, 'COMPLETED')
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})
