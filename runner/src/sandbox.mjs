import { chmod, copyFile, mkdir, mkdtemp, readdir, rm, stat } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

const SAFE_INHERITED_KEYS = [
  'PATH', 'LANG', 'LC_ALL', 'TERM', 'TZ',
  'SYSTEMROOT', 'SystemRoot', 'PATHEXT',
]

export const SCRUBBED_PROVIDER_KEYS = [
  'OPENAI_API_KEY', 'CODEX_API_KEY', 'ANTHROPIC_API_KEY',
  'GEMINI_API_KEY', 'GOOGLE_API_KEY', 'GOOGLE_APPLICATION_CREDENTIALS',
  'CLAUDE_CODE_OAUTH_TOKEN', 'GH_TOKEN', 'GITHUB_TOKEN',
  'AWS_ACCESS_KEY_ID', 'AWS_SECRET_ACCESS_KEY', 'AWS_SESSION_TOKEN',
  'SHIFTWORK_VAULT_KEY', 'SHIFTWORK_CAPABILITY_SIGNING_KEY',
  'SPRING_DATASOURCE_PASSWORD', 'SUPERMEMORY_API_KEY',
]

async function mkdirOwnerOnly(path) {
  await mkdir(path, { recursive: true, mode: 0o700 })
  if (process.platform !== 'win32') await chmod(path, 0o700)
  return path
}

async function copyAuthorizedFiles(sourceDir, targetDir, allowedNames) {
  if (!sourceDir) return
  let entries
  try {
    entries = await readdir(sourceDir, { withFileTypes: true })
  } catch {
    return
  }
  await mkdirOwnerOnly(targetDir)
  for (const entry of entries) {
    if (entry.isSymbolicLink()) continue
    if (allowedNames && !allowedNames.includes(entry.name)) continue
    const src = join(sourceDir, entry.name)
    const dst = join(targetDir, entry.name)
    const info = await stat(src).catch(() => null)
    if (!info || !info.isFile()) continue
    await copyFile(src, dst)
    if (process.platform !== 'win32') await chmod(dst, 0o600)
  }
}

export function extractSafeBaseEnv(sourceEnv = process.env) {
  const safe = {}
  for (const key of SAFE_INHERITED_KEYS) {
    if (sourceEnv[key] !== undefined) safe[key] = sourceEnv[key]
  }
  return safe
}

export function sanitizeGitEnvironment(sourceEnv = process.env, isolatedHome) {
  const env = extractSafeBaseEnv(sourceEnv)
  if (isolatedHome) {
    env.HOME = isolatedHome
    env.XDG_CONFIG_HOME = isolatedHome
  }
  env.GIT_TERMINAL_PROMPT = '0'
  env.GIT_CONFIG_NOSYSTEM = '1'
  env.GIT_CONFIG_GLOBAL = '/dev/null'
  env.GIT_AUTHOR_NAME = 'Shiftwork'
  env.GIT_AUTHOR_EMAIL = 'workspace@shiftwork.local'
  env.GIT_COMMITTER_NAME = 'Shiftwork'
  env.GIT_COMMITTER_EMAIL = 'workspace@shiftwork.local'
  return env
}

/**
 * Creates an ephemeral 0o700 per-run credential sandbox with isolated HOME, XDG_*,
 * TMPDIR, and provider homes, scrubbing all ambient provider keys and host secrets.
 */
export async function createRunSandbox({
  authKind,
  sourceEnv = process.env,
  authorizedOverrides = {},
} = {}) {
  const root = await mkdtemp(join(tmpdir(), 'shiftwork-sandbox-'))
  if (process.platform !== 'win32') await chmod(root, 0o700)
  try {
    const homeDir = await mkdirOwnerOnly(join(root, 'home'))
    const xdgConfigHome = await mkdirOwnerOnly(join(root, 'xdg-config'))
    const xdgDataHome = await mkdirOwnerOnly(join(root, 'xdg-data'))
    const xdgCacheHome = await mkdirOwnerOnly(join(root, 'xdg-cache'))
    const tmpDir = await mkdirOwnerOnly(join(root, 'tmp'))
    const workDir = await mkdirOwnerOnly(join(root, 'work'))
    const codexHome = await mkdirOwnerOnly(join(root, 'codex-home'))
    const claudeConfigDir = await mkdirOwnerOnly(join(root, 'claude-config'))
    const geminiCliHome = await mkdirOwnerOnly(join(root, 'gemini-home'))
    const antigravityConfigDir = await mkdirOwnerOnly(join(xdgConfigHome, 'agy'))

    const sourceCodex = sourceEnv.CODEX_HOME || (sourceEnv.HOME ? join(sourceEnv.HOME, '.codex') : null)
    if (authKind === 'LOCAL_CHATGPT_SUBSCRIPTION' && sourceCodex) {
      await copyAuthorizedFiles(sourceCodex, codexHome, ['auth.json', 'config.toml', 'version.json'])
    }
    const sourceClaude = sourceEnv.CLAUDE_CONFIG_DIR || (sourceEnv.HOME ? join(sourceEnv.HOME, '.claude') : null)
    if (authKind === 'LOCAL_CLAUDE_SUBSCRIPTION' && sourceClaude) {
      await copyAuthorizedFiles(sourceClaude, claudeConfigDir, ['.credentials.json', 'credentials.json', 'settings.json'])
    }
    if (authKind === 'LOCAL_ANTIGRAVITY_SUBSCRIPTION') {
      const sourceGemini = sourceEnv.GEMINI_CLI_HOME || (sourceEnv.HOME ? join(sourceEnv.HOME, '.gemini') : null)
      if (sourceGemini) {
        await copyAuthorizedFiles(sourceGemini, geminiCliHome, ['oauth_creds.json', 'google_accounts.json', 'settings.json'])
      }
      const sourceAgy = sourceEnv.ANTIGRAVITY_CONFIG_DIR
        || (sourceEnv.XDG_CONFIG_HOME ? join(sourceEnv.XDG_CONFIG_HOME, 'agy') : null)
        || (sourceEnv.HOME ? join(sourceEnv.HOME, '.config', 'agy') : null)
      if (sourceAgy) {
        await copyAuthorizedFiles(sourceAgy, antigravityConfigDir, ['auth.json', 'credentials.json', 'config.json'])
      }
    }

    const env = {
      ...extractSafeBaseEnv(sourceEnv),
      HOME: homeDir,
      USERPROFILE: homeDir,
      XDG_CONFIG_HOME: xdgConfigHome,
      XDG_DATA_HOME: xdgDataHome,
      XDG_CACHE_HOME: xdgCacheHome,
      TMPDIR: tmpDir,
      TEMP: tmpDir,
      TMP: tmpDir,
      CODEX_HOME: codexHome,
      CLAUDE_CONFIG_DIR: claudeConfigDir,
      GEMINI_CLI_HOME: geminiCliHome,
      ANTIGRAVITY_CONFIG_DIR: antigravityConfigDir,
      BROWSER: 'true',
      ...(sourceEnv.SHIFTWORK_CODEX_KEYRING === '1' ? { SHIFTWORK_CODEX_KEYRING: '1' } : {}),
    }

    for (const [key, value] of Object.entries(authorizedOverrides)) {
      if (key && value !== undefined && value !== null) {
        env[key] = String(value)
      }
    }

    return {
      root,
      homeDir,
      xdgConfigHome,
      xdgDataHome,
      xdgCacheHome,
      tmpDir,
      workDir,
      codexHome,
      claudeConfigDir,
      geminiCliHome,
      antigravityConfigDir,
      env,
      async cleanup() {
        await rm(root, { recursive: true, force: true })
      },
    }
  } catch (error) {
    await rm(root, { recursive: true, force: true }).catch(() => {})
    throw error
  }
}
