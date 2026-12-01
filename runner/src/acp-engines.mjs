import { spawnSync } from 'node:child_process'
import { accessSync, constants as fsConstants, realpathSync } from 'node:fs'
import { delimiter, isAbsolute, join, normalize, resolve } from 'node:path'

const SAFE_READ_TOOLS = new Set([
  'read', 'read_file', 'view_file', 'list_dir', 'list_files', 'glob', 'grep', 'search',
  'ripgrep', 'find_files', 'git_status', 'git_diff', 'git_log',
  'shiftwork_task_status', 'shiftwork_spill_read',
])

const WORKSPACE_EDIT_TOOLS = new Set([
  'write', 'write_file', 'edit', 'edit_file', 'replace_file_content', 'multi_replace_file_content',
  'apply_patch', 'patch', 'delete_file', 'create_file', 'mkdir', 'shiftwork_publish_artifact',
])

const SENSITIVE_TOOLS = new Set([
  'bash', 'shell', 'exec', 'run_command', 'terminal', 'command', 'process',
  'http', 'fetch', 'curl', 'wget', 'web_fetch', 'network',
  'git_push', 'gmail_search_recent', 'shiftwork_create_subtask', 'shiftwork_request_approval',
])

export const ACP_ENGINE_SPECS = {
  'codex-acp': {
    engineId: 'codex-acp',
    provider: 'OPENAI',
    candidates: [
      { bin: 'codex-acp', args: [] },
      { bin: 'codex', args: ['--acp'] },
    ],
  },
  'claude-agent-acp': {
    engineId: 'claude-agent-acp',
    provider: 'ANTHROPIC',
    candidates: [
      { bin: 'claude-agent-acp', args: [] },
      { bin: 'claude-code-acp', args: [] },
      { bin: 'claude', args: ['--acp'] },
    ],
  },
  'agy-acp': {
    engineId: 'agy-acp',
    provider: 'GEMINI',
    candidates: [
      { bin: 'agy', args: ['acp', '--stdio'] },
      { bin: 'gemini', args: ['--acp'] },
    ],
  },
  'hermes-acp': {
    engineId: 'hermes-acp',
    provider: 'OPENAI',
    candidates: [
      { bin: 'hermes-acp', args: [] },
      { bin: 'hermes', args: ['acp'] },
    ],
  },
  'openclaw-acp': {
    engineId: 'openclaw-acp',
    provider: 'OPENAI',
    candidates: [
      { bin: 'openclaw-acp', args: [] },
      { bin: 'openclaw', args: ['acp'] },
    ],
  },
  'opencode-acp': {
    engineId: 'opencode-acp',
    provider: 'OPENAI',
    candidates: [
      { bin: 'opencode', args: ['acp'] },
    ],
  },
}

export function defaultEngineForProvider(provider) {
  switch (provider) {
    case 'ANTHROPIC': return 'claude-agent-acp'
    case 'GEMINI': return 'agy-acp'
    default: return 'codex-acp'
  }
}

export function resolveInstalledBinary(bin, env = process.env, probe = spawnSync) {
  if (!bin) return null
  if (probe !== spawnSync) {
    const locator = process.platform === 'win32' ? 'where' : 'which'
    const res = probe(locator, [bin], { encoding: 'utf8', timeout: 2000, env, windowsHide: true })
    if (res.status === 0 && res.stdout?.trim()) {
      return res.stdout.trim().split(/\r?\n/)[0].trim()
    }
    return null
  }
  const pathValue = env?.PATH || env?.Path || ''
  if (!pathValue) return null
  const exts = process.platform === 'win32'
    ? (env.PATHEXT || '.EXE;.CMD;.BAT;.COM').split(';').filter(Boolean)
    : ['']
  for (const entry of pathValue.split(delimiter)) {
    if (!entry) continue
    for (const ext of exts) {
      const candidate = join(entry, bin.endsWith(ext) ? bin : bin + ext)
      try {
        accessSync(candidate, process.platform === 'win32' ? fsConstants.F_OK : fsConstants.X_OK)
        return candidate
      } catch {}
    }
  }
  return null
}

export function resolveAcpCommand(run, { env = process.env, commandOverride, probe = spawnSync } = {}) {
  const engineId = run?.acp?.engineId?.trim() || defaultEngineForProvider(run?.provider)
  if (commandOverride?.length) {
    return { engineId, command: commandOverride[0], args: commandOverride.slice(1) }
  }
  const spec = ACP_ENGINE_SPECS[engineId]
  if (!spec) return null
  for (const candidate of spec.candidates) {
    const resolved = resolveInstalledBinary(candidate.bin, env, probe)
    if (resolved) {
      return { engineId, command: resolved, args: candidate.args }
    }
  }
  return null
}

function realOrNormalized(targetPath) {
  const normalized = normalize(resolve(targetPath))
  try {
    return realpathSync(normalized)
  } catch {
    let cursor = normalized
    while (cursor && cursor !== '/' && cursor !== '.') {
      const parent = resolve(cursor, '..')
      if (parent === cursor) break
      try {
        const realParent = realpathSync(parent)
        const suffix = normalized.slice(parent.length).replace(/^[/\\]+/, '')
        return suffix ? resolve(realParent, suffix) : realParent
      } catch {
        cursor = parent
      }
    }
    return normalized
  }
}

function unwrapCandidatePath(value) {
  if (typeof value !== 'string') return null
  const trimmed = value.trim()
  if (!trimmed) return null
  if (trimmed.toLowerCase().startsWith('file://')) {
    try {
      const url = new URL(trimmed)
      return decodeURIComponent(url.pathname)
    } catch {
      return trimmed
    }
  }
  return trimmed
}

const SINGLE_PATH_KEYS = new Set([
  'path', 'filepath', 'file_path', 'file', 'filename',
  'dir', 'directory', 'cwd', 'target', 'targetpath', 'target_path',
  'source', 'destination', 'src', 'dest', 'dst', 'root', 'uri', 'url',
])
const ARRAY_PATH_KEYS = new Set(['paths', 'files', 'targets'])

export function extractCandidatePaths(node, out = [], depth = 0) {
  if (!node || typeof node !== 'object' || depth > 5) return out
  if (Array.isArray(node)) {
    for (const item of node) extractCandidatePaths(item, out, depth + 1)
    return out
  }
  for (const [k, v] of Object.entries(node)) {
    const key = k.toLowerCase()
    if (SINGLE_PATH_KEYS.has(key) && typeof v === 'string') {
      const candidate = unwrapCandidatePath(v)
      if (candidate) out.push(candidate)
    } else if (ARRAY_PATH_KEYS.has(key) && Array.isArray(v)) {
      for (const item of v) {
        if (typeof item === 'string') {
          const candidate = unwrapCandidatePath(item)
          if (candidate) out.push(candidate)
        }
      }
    } else if (v && typeof v === 'object') {
      extractCandidatePaths(v, out, depth + 1)
    }
  }
  return out
}

export function escapesWorktree(worktreeRoot, rawPath) {
  if (!rawPath || typeof rawPath !== 'string' || !worktreeRoot) return false
  const trimmed = rawPath.trim()
  if (!trimmed || trimmed.includes('\0')) return true
  const rootNorm = normalize(resolve(worktreeRoot))
  const rootReal = realOrNormalized(rootNorm)
  const resolved = isAbsolute(trimmed) ? normalize(trimmed) : normalize(resolve(rootNorm, trimmed))
  const within = (candidate, base) => candidate === base || candidate.startsWith(base + (base.endsWith('/') ? '' : '/'))
  if (!within(resolved, rootNorm)) return true
  const resolvedReal = realOrNormalized(resolved)
  return !within(resolvedReal, rootReal)
}

function isProtectedPath(rawPath) {
  const normalized = String(rawPath).replaceAll('\\', '/').trim()
  const parts = normalized.split('/').filter(Boolean)
  const resolvedParts = []
  for (const seg of parts) {
    if (seg === '.' || !seg) continue
    if (seg === '..') {
      if (resolvedParts.length > 0) resolvedParts.pop()
      continue
    }
    resolvedParts.push(seg.toLowerCase())
  }
  if (resolvedParts.includes('.git')) return true
  const baseName = resolvedParts.at(-1) || ''
  return baseName === '.env' || baseName.startsWith('.env.')
}

export function evaluatePermissionRequest(worktreeRoot, params, { allowWorkspaceWrite = true } = {}) {
  const toolCall = params?.toolCall ?? {}
  const rawName = toolCall.title || toolCall.toolName || 'tool'
  const toolName = String(rawName).trim().toLowerCase()
  const kind = String(toolCall.kind || '').trim().toLowerCase()
  const paths = extractCandidatePaths(params)

  for (const rawPath of paths) {
    if (escapesWorktree(worktreeRoot, rawPath)) {
      return {
        decision: 'DENY_OUT_OF_WORKTREE',
        toolName: rawName,
        category: kind || 'tool',
        reason: 'Path escapes assigned run worktree: ' + rawPath,
        paths,
      }
    }
  }

  for (const p of paths) {
    if (isProtectedPath(p)) {
      return {
        decision: 'ESCALATE_APPROVAL',
        toolName: rawName,
        category: 'protected_path',
        reason: 'Accessing protected path requires owner approval',
        paths,
      }
    }
  }

  if (SAFE_READ_TOOLS.has(toolName) || kind === 'read') {
    if (worktreeRoot && paths.length === 0) {
      return {
        decision: 'ESCALATE_APPROVAL',
        toolName: rawName,
        category: 'read',
        reason: 'Read tool omitted verifiable worktree path',
        paths,
      }
    }
    return { decision: 'AUTO_ALLOW', toolName: rawName, category: 'read', reason: 'Worktree read allowed', paths }
  }

  if ((WORKSPACE_EDIT_TOOLS.has(toolName) || kind === 'edit') && allowWorkspaceWrite && worktreeRoot) {
    if (paths.length === 0) {
      return {
        decision: 'ESCALATE_APPROVAL',
        toolName: rawName,
        category: 'edit',
        reason: 'Edit tool omitted verifiable worktree path',
        paths,
      }
    }
    return { decision: 'AUTO_ALLOW', toolName: rawName, category: 'edit', reason: 'Worktree edit allowed', paths }
  }

  const category = ['execute', 'bash'].includes(kind) || ['bash', 'shell', 'run_command'].includes(toolName)
    ? 'execute' : (kind || 'tool')
  if (SENSITIVE_TOOLS.has(toolName) || ['execute', 'bash', 'fetch'].includes(kind)) {
    return {
      decision: 'ESCALATE_APPROVAL',
      toolName: rawName,
      category,
      reason: 'Sensitive operation requires human approval',
      paths,
    }
  }

  return {
    decision: 'ESCALATE_APPROVAL',
    toolName: rawName,
    category,
    reason: 'Operation requires owner approval',
    paths,
  }
}

export function selectPermissionOptionId(options, allow) {
  if (!Array.isArray(options) || options.length === 0) return allow ? 'allow-once' : 'reject-once'
  const preferred = allow ? 'allow_once' : 'reject_once'
  const fallback = allow ? 'allow_always' : 'reject_always'
  for (const opt of options) {
    if (opt?.kind === preferred && opt.optionId) return opt.optionId
  }
  for (const opt of options) {
    if (opt?.kind === fallback && opt.optionId) return opt.optionId
  }
  for (const opt of options) {
    const isAllow = String(opt?.kind || '').startsWith('allow')
    if (isAllow === allow && opt?.optionId) return opt.optionId
  }
  return allow ? 'allow-once' : 'reject-once'
}
