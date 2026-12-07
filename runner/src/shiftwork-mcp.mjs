#!/usr/bin/env node
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'
import { apiOrigin } from './protocol.mjs'
import { runWebPreviewVerification } from './web-preview-verifier.mjs'

export const SHIFTWORK_MCP_TOOLS = [
  {
    name: 'shiftwork_task_status',
    description: 'Fetch current Shiftwork task details, status, dependencies, clarifications, and linked documents.',
    inputSchema: {
      type: 'object',
      properties: {
        taskId: { type: 'string', description: 'Optional task UUID; defaults to the active run task.' },
      },
    },
  },
  {
    name: 'shiftwork_create_subtask',
    description: 'Create or propose a subtask under the current Shiftwork task according to agent permissions.',
    inputSchema: {
      type: 'object',
      required: ['title'],
      properties: {
        title: { type: 'string' },
        description: { type: 'string' },
        priority: { type: 'string', enum: ['LOW', 'MEDIUM', 'HIGH', 'URGENT'] },
        parentTaskId: { type: 'string' },
        acceptanceCriteria: { type: 'string' },
        assignedAgentId: { type: 'string' },
        idempotencyKey: { type: 'string' },
      },
    },
  },
  {
    name: 'shiftwork_request_approval',
    description: 'Request human owner approval for a gated or sensitive operation.',
    inputSchema: {
      type: 'object',
      required: ['summary'],
      properties: {
        actionKind: { type: 'string' },
        summary: { type: 'string' },
        payloadDiff: { type: 'object' },
        riskTier: { type: 'string' },
        pauseRun: { type: 'boolean' },
      },
    },
  },
  {
    name: 'shiftwork_publish_artifact',
    description: 'Publish a persistent company document artifact attributed to this agent run.',
    inputSchema: {
      type: 'object',
      required: ['title', 'content'],
      properties: {
        title: { type: 'string' },
        content: { type: 'string' },
      },
    },
  },
  {
    name: 'shiftwork_spill_read',
    description: 'Read paged slices or regex grep matches from a large-output Spill-Store artifact belonging to this run.',
    inputSchema: {
      type: 'object',
      required: ['spillId'],
      properties: {
        spillId: { type: 'string' },
        cursor: { type: 'string' },
        startLine: { type: 'integer' },
        limit: { type: 'integer' },
        grep: { type: 'string' },
        byteOffset: { type: 'integer' },
        maxBytes: { type: 'integer' },
      },
    },
  },
  {
    name: 'gmail_search_recent',
    description: 'Capability-verified read-only search over authorized Gmail messages (D-129).',
    inputSchema: {
      type: 'object',
      properties: {
        toolConnectionId: { type: 'string' },
        query: { type: 'string' },
        maxResults: { type: 'integer' },
      },
    },
  },
  {
    name: 'verify_web_preview',
    description: 'Serve generated HTML/CSS/JS inside the isolated run worktree and verify it in headless Chromium across desktop (1440x900) and mobile (390x844) viewports, capturing console/page errors, failed assets, broken images, horizontal overflow, and screenshots.',
    inputSchema: {
      type: 'object',
      properties: {
        entryPath: { type: 'string', description: 'Entry HTML file relative to worktree root (default: index.html).' },
        routes: {
          type: 'array',
          items: { type: 'string' },
          description: 'Routes to inspect (default: ["/"]).',
        },
        waitMs: { type: 'integer', description: 'Post-load settle delay in milliseconds (default: 350).' },
      },
    },
  },
  {
    name: 'shiftwork_sync_milestones',
    description: 'Sync feature_list.json progress milestones for the current Shiftwork run.',
    inputSchema: {
      type: 'object',
      required: ['items'],
      properties: {
        initScriptPath: { type: 'string' },
        items: { type: 'array', items: { type: 'object' } },
      },
    },
  },
  {
    name: 'shiftwork_memory_recall',
    description: 'Search 3-tier Shiftwork memories and learned SKILL.md playbooks relevant to the current task or error.',
    inputSchema: {
      type: 'object',
      properties: {
        query: { type: 'string' },
        limit: { type: 'integer' },
      },
    },
  },
  {
    name: 'shiftwork_memory_write',
    description: 'Persist a concise episodic or archival memory record for future runs.',
    inputSchema: {
      type: 'object',
      required: ['memoryKey', 'content'],
      properties: {
        tier: { type: 'string', enum: ['CORE', 'EPISODIC', 'ARCHIVAL'] },
        scope: { type: 'string', enum: ['AGENT', 'TASK', 'COMPANY'] },
        memoryKey: { type: 'string' },
        title: { type: 'string' },
        content: { type: 'string' },
        tags: { type: 'array', items: { type: 'string' } },
        importance: { type: 'integer' },
      },
    },
  },
  {
    name: 'shiftwork_skill_save',
    description: 'Synthesize and save a reusable .agents/skills/<slug>/SKILL.md playbook after a verified solution.',
    inputSchema: {
      type: 'object',
      required: ['slug', 'skillMarkdown'],
      properties: {
        slug: { type: 'string' },
        title: { type: 'string' },
        summary: { type: 'string' },
        skillMarkdown: { type: 'string' },
        triggerKeywords: { type: 'array', items: { type: 'string' } },
      },
    },
  },
]

const TOOL_ENDPOINTS = {
  shiftwork_task_status: '/api/mcp/tools/task-status',
  shiftwork_create_subtask: '/api/mcp/tools/create-subtask',
  shiftwork_request_approval: '/api/mcp/tools/request-approval',
  shiftwork_publish_artifact: '/api/mcp/tools/publish-artifact',
  shiftwork_spill_read: '/api/mcp/tools/spill-read',
  gmail_search_recent: '/api/mcp/tools/gmail-search',
  verify_web_preview: '/api/mcp/tools/verify-web-preview',
  shiftwork_sync_milestones: '/api/mcp/tools/sync-milestones',
  shiftwork_memory_recall: '/api/mcp/tools/memory-recall',
  shiftwork_memory_write: '/api/mcp/tools/memory-write',
  shiftwork_skill_save: '/api/mcp/tools/skill-save',
}

export async function invokeMcpBridgeTool(toolName, args, { origin, token, fetchImpl = fetch, workDir = process.cwd() } = {}) {
  if (toolName === 'verify_web_preview') {
    const verification = await runWebPreviewVerification({
      workDir: args?.workDir || workDir,
      entryPath: args?.entryPath || 'index.html',
      routes: args?.routes,
      waitMs: args?.waitMs,
    })
    if (origin && token) {
      const url = apiOrigin(origin) + TOOL_ENDPOINTS.verify_web_preview
      const res = await fetchImpl(url, {
        method: 'POST',
        redirect: 'error',
        headers: {
          'Content-Type': 'application/json',
          Authorization: 'Bearer ' + token,
          'X-Shiftwork-Capability-Token': token,
        },
        body: JSON.stringify(verification),
        signal: AbortSignal.timeout(30000),
      })
      const text = await res.text()
      if (!res.ok) {
        return {
          isError: true,
          content: [{ type: 'text', text: text || JSON.stringify({ status: res.status }) }],
        }
      }
      return {
        isError: verification.status !== 'PASSED',
        content: [{ type: 'text', text: text || '{}' }],
      }
    }
    const sanitized = {
      ...verification,
      screenshots: (verification.screenshots || []).map(s => ({
        route: s.route,
        viewport: s.viewport,
        contentType: s.contentType,
        bytes: Buffer.from(s.base64 || '', 'base64').length,
      })),
    }
    return {
      isError: verification.status !== 'PASSED',
      content: [{ type: 'text', text: JSON.stringify(sanitized) }],
    }
  }
  const path = TOOL_ENDPOINTS[toolName]
  if (!path) {
    return {
      isError: true,
      content: [{ type: 'text', text: JSON.stringify({ code: 'UNKNOWN_TOOL', message: 'Unknown tool: ' + toolName }) }],
    }
  }
  if (!token) {
    return {
      isError: true,
      content: [{ type: 'text', text: JSON.stringify({ code: 'INVALID_CAPABILITY_TOKEN', message: 'Missing SHIFTWORK_MCP_TOKEN' }) }],
    }
  }
  const url = apiOrigin(origin) + path
  const res = await fetchImpl(url, {
    method: 'POST',
    redirect: 'error',
    headers: {
      'Content-Type': 'application/json',
      Authorization: 'Bearer ' + token,
      'X-Shiftwork-Capability-Token': token,
    },
    body: JSON.stringify(args ?? {}),
    signal: AbortSignal.timeout(15000),
  })
  const text = await res.text()
  if (!res.ok) {
    return {
      isError: true,
      content: [{ type: 'text', text: text || JSON.stringify({ status: res.status }) }],
    }
  }
  return {
    isError: false,
    content: [{ type: 'text', text: text || '{}' }],
  }
}

export function createMcpHandler({ origin, token, callTool = invokeMcpBridgeTool, fetchImpl = fetch } = {}) {
  return async message => {
    const { id, method, params } = message || {}
    if (!method) return null
    if (method === 'notifications/initialized' || id === undefined || id === null) {
      return null
    }
    try {
      if (method === 'initialize') {
        return {
          jsonrpc: '2.0',
          id,
          result: {
            protocolVersion: '2024-11-05',
            capabilities: { tools: {} },
            serverInfo: { name: 'shiftwork-mcp', version: '2.0.0' },
          },
        }
      }
      if (method === 'tools/list') {
        return {
          jsonrpc: '2.0',
          id,
          result: { tools: SHIFTWORK_MCP_TOOLS },
        }
      }
      if (method === 'tools/call') {
        const result = await callTool(params?.name, params?.arguments ?? {}, { origin, token, fetchImpl })
        return { jsonrpc: '2.0', id, result }
      }
      return {
        jsonrpc: '2.0',
        id,
        error: { code: -32601, message: 'Method not found: ' + method },
      }
    } catch (err) {
      return {
        jsonrpc: '2.0',
        id,
        error: { code: -32000, message: err?.message || 'Internal MCP bridge error' },
      }
    }
  }
}

export function serveMcpStdio({
  stdin = process.stdin,
  stdout = process.stdout,
  origin = process.env.SHIFTWORK_API_URL,
  token = process.env.SHIFTWORK_MCP_TOKEN,
  fetchImpl = fetch,
} = {}) {
  const handle = createMcpHandler({ origin, token, fetchImpl })
  const rl = createInterface({ input: stdin, crlfDelay: Infinity })
  rl.on('line', async line => {
    const trimmed = line.trim()
    if (!trimmed) return
    let parsed
    try {
      parsed = JSON.parse(trimmed)
    } catch {
      stdout.write(JSON.stringify({ jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } }) + '\n')
      return
    }
    const response = await handle(parsed)
    if (response) {
      stdout.write(JSON.stringify(response) + '\n')
    }
  })
  return rl
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  serveMcpStdio()
}
