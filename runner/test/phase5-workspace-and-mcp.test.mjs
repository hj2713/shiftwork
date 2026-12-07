import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { execFileSync } from 'node:child_process'
import { SHIFTWORK_MCP_TOOLS } from '../src/shiftwork-mcp.mjs'

test('Phase 5: SHIFTWORK_MCP_TOOLS exposes memory, skill, and milestone sync tools', () => {
  const names = new Set(SHIFTWORK_MCP_TOOLS.map((t) => t.name))
  assert.ok(names.has('shiftwork_sync_milestones'))
  assert.ok(names.has('shiftwork_memory_recall'))
  assert.ok(names.has('shiftwork_memory_write'))
  assert.ok(names.has('shiftwork_skill_save'))
})

test('Phase 5: neutral git write-tree snapshot captures and restores changes without creating commits', () => {
  const dir = mkdtempSync(join(tmpdir(), 'sw-phase5-tree-'))
  try {
    execFileSync('git', ['init', '-b', 'main'], { cwd: dir })
    execFileSync('git', ['config', 'user.email', 'test@shiftwork.local'], { cwd: dir })
    execFileSync('git', ['config', 'user.name', 'Shiftwork Test'], { cwd: dir })
    writeFileSync(join(dir, 'app.txt'), 'v1\n')
    execFileSync('git', ['add', '-A'], { cwd: dir })
    execFileSync('git', ['commit', '-m', 'init'], { cwd: dir })
    const initialCommit = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: dir, encoding: 'utf8' }).trim()

    // Modify file and capture neutral git write-tree
    writeFileSync(join(dir, 'app.txt'), 'v2-checkpoint\n')
    execFileSync('git', ['add', '-A'], { cwd: dir })
    const treeSha = execFileSync('git', ['write-tree'], { cwd: dir, encoding: 'utf8' }).trim()
    assert.match(treeSha, /^[0-9a-f]{40}$/)
    assert.equal(execFileSync('git', ['rev-parse', 'HEAD'], { cwd: dir, encoding: 'utf8' }).trim(), initialCommit)

    // Mutate file further, then restore from neutral treeSha
    writeFileSync(join(dir, 'app.txt'), 'broken-loop-output\n')
    execFileSync('git', ['read-tree', '--reset', '-u', treeSha], { cwd: dir })
    const restored = execFileSync('git', ['show', ':app.txt'], { cwd: dir, encoding: 'utf8' })
    assert.equal(restored, 'v2-checkpoint\n')
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})
