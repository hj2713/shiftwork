import { execFile } from 'node:child_process'
import { chmod, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { promisify } from 'node:util'
import { configPath } from './protocol.mjs'
import { sanitizeGitEnvironment } from './sandbox.mjs'

const execFileAsync = promisify(execFile)
const companyQueues = new Map()

function withCompanyLock(companyId, task) {
  const prev = companyQueues.get(companyId) ?? Promise.resolve()
  const next = prev.catch(() => {}).then(task)
  companyQueues.set(companyId, next)
  return next.finally(() => {
    if (companyQueues.get(companyId) === next) companyQueues.delete(companyId)
  })
}

async function runGit(cwd, gitHome, args, env = process.env) {
  const { stdout, stderr } = await execFileAsync('git', args, {
    cwd,
    env: sanitizeGitEnvironment(env, gitHome),
    timeout: 30000,
    maxBuffer: 4 * 1024 * 1024,
  })
  return { stdout: stdout.trim(), stderr: stderr.trim() }
}

async function tryGit(cwd, gitHome, args, env = process.env) {
  try {
    return { ok: true, ...(await runGit(cwd, gitHome, args, env)) }
  } catch (error) {
    return { ok: false, stdout: error.stdout?.trim() ?? '', stderr: error.stderr?.trim() ?? error.message }
  }
}

async function ensureLocalCompanyRepo(repoDir, gitHome, baseBranch, env) {
  await mkdir(repoDir, { recursive: true, mode: 0o700 })
  await mkdir(gitHome, { recursive: true, mode: 0o700 })
  if (process.platform !== 'win32') await chmod(gitHome, 0o700)

  const hasHead = await tryGit(repoDir, gitHome, ['rev-parse', '--verify', 'HEAD'], env)
  if (hasHead.ok) return

  const init = await tryGit(repoDir, gitHome, ['init', '-b', baseBranch], env)
  if (!init.ok) {
    await runGit(repoDir, gitHome, ['init'], env)
    await runGit(repoDir, gitHome, ['symbolic-ref', 'HEAD', 'refs/heads/' + baseBranch], env)
  }
  await writeFile(join(repoDir, '.gitignore'), '.DS_Store\nnode_modules/\n.env\n.env.*\n*.log\ntmp/\n', 'utf8')
  await runGit(repoDir, gitHome, ['add', '-A'], env)
  await runGit(repoDir, gitHome, ['commit', '-m', 'Initialize Shiftwork runner workspace'], env)
}

async function syncBundleIntoRepo(repoDir, gitHome, baseBranch, bundleBytes, env) {
  const tempBundle = join(gitHome, 'sync-' + Date.now() + '.bundle')
  await mkdir(gitHome, { recursive: true, mode: 0o700 })
  await writeFile(tempBundle, bundleBytes, { mode: 0o600 })
  try {
    const hasGit = await tryGit(repoDir, gitHome, ['rev-parse', '--is-inside-work-tree'], env)
    if (!hasGit.ok) {
      await mkdir(repoDir, { recursive: true, mode: 0o700 })
      const init = await tryGit(repoDir, gitHome, ['init', '-b', baseBranch], env)
      if (!init.ok) {
        await runGit(repoDir, gitHome, ['init'], env)
        await runGit(repoDir, gitHome, ['symbolic-ref', 'HEAD', 'refs/heads/' + baseBranch], env)
      }
    }
    await runGit(repoDir, gitHome, ['fetch', tempBundle, `refs/heads/${baseBranch}:refs/heads/${baseBranch}`], env)
    await runGit(repoDir, gitHome, ['checkout', '-f', baseBranch], env)
  } finally {
    await rm(tempBundle, { force: true })
  }
}

/**
 * Provisions an isolated per-run git worktree for a claimed runner job when workspace metadata is present,
 * falling back to an ephemeral sandboxed working directory otherwise.
 */
export async function prepareRunWorkspace(run, { client, workspaceRoot, env = process.env } = {}) {
  if (!run?.workspace || !run.companyId || !run.runId) {
    const ephemeral = await mkdtemp(join(tmpdir(), 'shiftwork-run-'))
    if (process.platform !== 'win32') await chmod(ephemeral, 0o700)
    return {
      workDir: ephemeral,
      runBranch: null,
      baseCommitSha: null,
      async inspectOutcome() { return undefined },
      async cleanup() { await rm(ephemeral, { recursive: true, force: true }) },
    }
  }

  const baseDir = workspaceRoot || join(dirname(configPath(env)), 'workspaces')
  const companyDir = join(baseDir, run.companyId)
  const repoDir = join(companyDir, 'repo')
  const worktreesDir = join(companyDir, 'worktrees')
  const gitHome = join(companyDir, '.git-home')
  const worktreeDir = join(worktreesDir, run.runId)
  const baseBranch = run.workspace.baseBranch || 'main'
  const runBranch = run.workspace.runBranch || ('shiftwork/run/' + run.runId)

  const baseCommitSha = await withCompanyLock(run.companyId, async () => {
    await mkdir(worktreesDir, { recursive: true, mode: 0o700 })
    let synced = false
    if (typeof client?.getBuffer === 'function') {
      try {
        const bundle = await client.getBuffer(`/companies/${run.companyId}/workspace/bundle`)
        if (bundle && bundle.length > 0) {
          await syncBundleIntoRepo(repoDir, gitHome, baseBranch, bundle, env)
          synced = true
        }
      } catch {
        // Fallback to local repo initialization if bundle endpoint is unavailable in tests.
      }
    }
    if (!synced) {
      await ensureLocalCompanyRepo(repoDir, gitHome, baseBranch, env)
    }
    const shaRes = await runGit(repoDir, gitHome, ['rev-parse', '--verify', baseBranch], env)
    await tryGit(repoDir, gitHome, ['worktree', 'prune', '--expire', 'now'], env)
    await tryGit(repoDir, gitHome, ['worktree', 'remove', '--force', worktreeDir], env)
    await rm(worktreeDir, { recursive: true, force: true })
    await runGit(repoDir, gitHome, ['worktree', 'add', '-B', runBranch, worktreeDir, shaRes.stdout], env)
    return shaRes.stdout
  })

  async function autoCommitDirtyWorktree() {
    const status = await tryGit(worktreeDir, gitHome, ['status', '--porcelain'], env)
    if (!status.ok || !status.stdout) return
    await tryGit(worktreeDir, gitHome, ['add', '-A'], env)
    await tryGit(worktreeDir, gitHome, ['reset', '-q', '--', '.env', '.env.*', '*.key', '*.pem', '*.p12'], env)
    const diffCheck = await tryGit(worktreeDir, gitHome, ['diff', '--cached', '--quiet'], env)
    if (diffCheck.ok) return
    const trailerLines = [`Shiftwork-Run: ${run.runId}`]
    if (run.taskKey) trailerLines.unshift(`Shiftwork-Task: ${run.taskKey}`)
    const message = `Shiftwork runner checkpoint\n\n${trailerLines.join('\n')}`
    await tryGit(worktreeDir, gitHome, ['commit', '-m', message], env)
  }

  return {
    workDir: worktreeDir,
    runBranch,
    baseCommitSha,
    async writeTreeSnapshot() {
      await tryGit(worktreeDir, gitHome, ['add', '-A'], env)
      await tryGit(worktreeDir, gitHome, ['reset', '-q', '--', '.env', '.env.*', '*.key', '*.pem', '*.p12'], env)
      const res = await runGit(worktreeDir, gitHome, ['write-tree'], env)
      return res.stdout.trim()
    },
    async restoreTreeSnapshot(treeSha) {
      if (!treeSha || !/^[0-9a-fA-F]{7,64}$/.test(treeSha.trim())) {
        throw new Error(`Invalid treeSha: ${treeSha}`)
      }
      await runGit(worktreeDir, gitHome, ['read-tree', '--reset', '-u', treeSha.trim()], env)
    },
    async inspectOutcome() {
      await autoCommitDirtyWorktree()
      const head = await tryGit(worktreeDir, gitHome, ['rev-parse', '--verify', 'HEAD'], env)
      const status = await tryGit(worktreeDir, gitHome, ['status', '--porcelain'], env)
      const headSha = head.ok ? head.stdout : baseCommitSha
      const hasChanges = (status.ok && status.stdout.length > 0) || (headSha && headSha !== baseCommitSha)
      let commits = []
      let diffStat
      if (headSha && baseCommitSha && headSha !== baseCommitSha) {
        const range = `${baseCommitSha}..${headSha}`
        const logRes = await tryGit(worktreeDir, gitHome, [
          'log', '--reverse', '-n', '25', '--format=%H%x1f%h%x1f%s%x1f%an%x1f%cI%x1e', range,
        ], env)
        if (logRes.ok && logRes.stdout) {
          commits = logRes.stdout
            .split('\x1e')
            .map((entry) => entry.trim())
            .filter(Boolean)
            .map((entry) => {
              const [sha, shortSha, subject, authorName, committedAt] = entry.split('\x1f')
              return { sha, shortSha, subject, authorName, committedAt }
            })
            .filter((item) => item.sha && item.subject)
        }
        const numRes = await tryGit(worktreeDir, gitHome, ['diff', '--numstat', '-M', range], env)
        if (numRes.ok && numRes.stdout) {
          let filesChanged = 0
          let insertions = 0
          let deletions = 0
          const files = []
          for (const line of numRes.stdout.split('\n')) {
            if (!line.trim()) continue
            const [rawIns, rawDel, path] = line.split('\t')
            if (!path) continue
            const ins = Number.isFinite(Number(rawIns)) ? Math.max(0, Number(rawIns)) : 0
            const del = Number.isFinite(Number(rawDel)) ? Math.max(0, Number(rawDel)) : 0
            filesChanged += 1
            insertions += ins
            deletions += del
            if (files.length < 50) {
              files.push({ path: path.trim(), insertions: ins, deletions: del, status: 'MODIFIED' })
            }
          }
          diffStat = { filesChanged, insertions, deletions, files, truncated: filesChanged > 50 }
        }
      }
      return {
        runBranch,
        baseCommitSha,
        headCommitSha: headSha,
        hasChanges: Boolean(hasChanges),
        commits,
        diffStat,
      }
    },
    async createRunBundle() {
      return withCompanyLock(run.companyId, async () => {
        await autoCommitDirtyWorktree()
        const refRes = await tryGit(repoDir, gitHome, ['rev-parse', '--verify', `refs/heads/${runBranch}`], env)
        if (!refRes.ok || !refRes.stdout) return null
        const bundleFile = join(gitHome, `upload-${run.runId}-${Date.now()}.bundle`)
        try {
          await runGit(repoDir, gitHome, ['bundle', 'create', bundleFile, `refs/heads/${runBranch}`], env)
          return await readFile(bundleFile)
        } finally {
          await rm(bundleFile, { force: true })
        }
      })
    },
    async cleanup({ removeWorktree = true, preserveBranch = true } = {}) {
      if (!removeWorktree) return
      await withCompanyLock(run.companyId, async () => {
        await tryGit(repoDir, gitHome, ['worktree', 'remove', '--force', worktreeDir], env)
        await rm(worktreeDir, { recursive: true, force: true })
        await tryGit(repoDir, gitHome, ['worktree', 'prune'], env)
        if (!preserveBranch) {
          await tryGit(repoDir, gitHome, ['branch', '-D', runBranch], env)
        }
      })
    },
  }
}
