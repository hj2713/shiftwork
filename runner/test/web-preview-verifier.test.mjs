import assert from 'node:assert/strict'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { createMcpHandler, SHIFTWORK_MCP_TOOLS } from '../src/shiftwork-mcp.mjs'
import { findHeadlessBrowserBinary, runWebPreviewVerification } from '../src/web-preview-verifier.mjs'

const HAS_BROWSER = Boolean(findHeadlessBrowserBinary())

test('SHIFTWORK_MCP_TOOLS includes verify_web_preview', () => {
  const tool = SHIFTWORK_MCP_TOOLS.find(t => t.name === 'verify_web_preview')
  assert.ok(tool)
  assert.ok(tool.inputSchema?.properties?.entryPath)
  assert.ok(tool.inputSchema?.properties?.routes)
})

test('verify_web_preview fails cleanly on broken HTML fixture with console error, broken image, and overflow', { skip: !HAS_BROWSER }, async () => {
  const dir = mkdtempSync(join(tmpdir(), 'shiftwork-web-broken-'))
  try {
    writeFileSync(join(dir, 'index.html'), `<!doctype html>
<html>
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"></head>
<body style="margin:0;">
  <div style="width: 2200px; height: 40px; background: red;">Overflow box</div>
  <img src="/does-not-exist.png" alt="broken">
  <script>
    console.error('deliberate console failure');
    setTimeout(() => { throw new Error('deliberate uncaught error'); }, 10);
  </script>
</body>
</html>`)
    const result = await runWebPreviewVerification({ workDir: dir, entryPath: 'index.html', routes: ['/'], waitMs: 200 })
    assert.equal(result.status, 'FAILED')
    assert.equal(result.checks.length, 2) // desktop + mobile
    assert.ok(result.consoleErrorCount >= 1)
    assert.ok(result.pageErrorCount >= 1)
    assert.ok(result.brokenImageCount >= 1)
    assert.ok(result.overflowCount >= 1)
    assert.equal(result.screenshots.length, 2)
    for (const shot of result.screenshots) {
      assert.equal(shot.contentType, 'image/png')
      assert.ok(Buffer.from(shot.base64, 'base64').length > 500)
    }
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test('verify_web_preview passes on clean responsive HTML fixture via MCP handler', { skip: !HAS_BROWSER }, async () => {
  const dir = mkdtempSync(join(tmpdir(), 'shiftwork-web-clean-'))
  try {
    writeFileSync(join(dir, 'styles.css'), `
      * { box-sizing: border-box; }
      body { margin: 0; font-family: system-ui, sans-serif; padding: 16px; max-width: 100%; }
      .hero { max-width: 960px; margin: 0 auto; }
    `)
    writeFileSync(join(dir, 'index.html'), `<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <link rel="stylesheet" href="/styles.css">
  <title>Clean Fixture</title>
</head>
<body>
  <main class="hero">
    <h1>Sam Altman</h1>
    <p>Clean responsive fixture with zero errors.</p>
  </main>
</body>
</html>`)
    const handler = createMcpHandler({})
    const resp = await handler({
      jsonrpc: '2.0',
      id: 42,
      method: 'tools/call',
      params: { name: 'verify_web_preview', arguments: { workDir: dir, entryPath: 'index.html', routes: ['/'], waitMs: 150 } },
    })
    assert.equal(resp.result.isError, false)
    const parsed = JSON.parse(resp.result.content[0].text)
    assert.equal(parsed.status, 'PASSED')
    assert.equal(parsed.consoleErrorCount, 0)
    assert.equal(parsed.pageErrorCount, 0)
    assert.equal(parsed.failedAssetCount, 0)
    assert.equal(parsed.brokenImageCount, 0)
    assert.equal(parsed.overflowCount, 0)
    assert.equal(parsed.screenshots.length, 2)
    assert.ok(parsed.screenshots[0].bytes > 500)
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})
