import { spawn } from 'node:child_process'
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync } from 'node:fs'
import { createServer } from 'node:http'
import { homedir, tmpdir } from 'node:os'
import { extname, join, normalize, resolve, sep } from 'node:path'

const DEFAULT_VIEWPORTS = [
  { name: 'desktop', width: 1440, height: 900, mobile: false, deviceScaleFactor: 1 },
  { name: 'mobile', width: 390, height: 844, mobile: true, deviceScaleFactor: 2 },
]

const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.htm': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.gif': 'image/gif',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.txt': 'text/plain; charset=utf-8',
}

export function findHeadlessBrowserBinary() {
  const override = process.env.SHIFTWORK_BROWSER_BIN?.trim()
  if (override && existsSync(override)) {
    return override
  }

  const cacheRoots = [
    join(homedir(), 'Library', 'Caches', 'ms-playwright'),
    join(homedir(), '.cache', 'ms-playwright'),
  ]
  for (const cacheRoot of cacheRoots) {
    if (!existsSync(cacheRoot)) continue
    let entries = []
    try {
      entries = readdirSync(cacheRoot).sort().reverse()
    } catch {
      continue
    }
    for (const entry of entries) {
      const base = join(cacheRoot, entry)
      const candidates = [
        join(base, 'chrome-headless-shell-mac-arm64', 'chrome-headless-shell'),
        join(base, 'chrome-headless-shell-mac-x64', 'chrome-headless-shell'),
        join(base, 'chrome-headless-shell-linux', 'chrome-headless-shell'),
        join(base, 'chrome-mac-arm64', 'Google Chrome for Testing.app', 'Contents', 'MacOS', 'Google Chrome for Testing'),
        join(base, 'chrome-mac', 'Chromium.app', 'Contents', 'MacOS', 'Chromium'),
        join(base, 'chrome-linux', 'chrome'),
      ]
      for (const candidate of candidates) {
        if (existsSync(candidate)) return candidate
      }
    }
  }

  const systemCandidates = [
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    '/Applications/Chromium.app/Contents/MacOS/Chromium',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
  ]
  for (const candidate of systemCandidates) {
    if (existsSync(candidate)) return candidate
  }
  return null
}

function resolveInsideRoot(rootDir, requestedPath) {
  const rootResolved = resolve(rootDir)
  const cleanRel = String(requestedPath || 'index.html').replace(/^\/+/, '')
  const candidate = resolve(rootResolved, cleanRel)
  if (candidate !== rootResolved && !candidate.startsWith(rootResolved + sep)) {
    throw new Error(`Path escapes workspace root: ${requestedPath}`)
  }
  return candidate
}

async function startStaticPreviewServer(rootDir, entryPath = 'index.html') {
  const rootResolved = resolve(rootDir)
  const entryResolved = resolveInsideRoot(rootResolved, entryPath)
  const server = createServer((req, res) => {
    try {
      const reqUrl = new URL(req.url || '/', 'http://127.0.0.1')
      let relPath = decodeURIComponent(reqUrl.pathname || '/')
      if (relPath === '/') {
        relPath = '/' + String(entryPath || 'index.html').replace(/^\/+/, '')
      }
      const normalized = normalize(relPath).replace(/^(\.\.[/\\])+/, '')
      let target = resolve(rootResolved, normalized.replace(/^\/+/, ''))
      if (target !== rootResolved && !target.startsWith(rootResolved + sep)) {
        res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' })
        res.end('Forbidden')
        return
      }
      if (existsSync(target) && statSync(target).isDirectory()) {
        const indexInDir = join(target, 'index.html')
        target = existsSync(indexInDir) ? indexInDir : entryResolved
      }
      if (!existsSync(target) || !statSync(target).isFile()) {
        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' })
        res.end('Not found')
        return
      }
      const ext = extname(target).toLowerCase()
      res.writeHead(200, {
        'Content-Type': MIME_TYPES[ext] || 'application/octet-stream',
        'Cache-Control': 'no-store',
      })
      res.end(readFileSync(target))
    } catch {
      res.writeHead(500, { 'Content-Type': 'text/plain; charset=utf-8' })
      res.end('Internal server error')
    }
  })

  await new Promise((resolveListen, rejectListen) => {
    server.once('error', rejectListen)
    server.listen(0, '127.0.0.1', resolveListen)
  })
  const addr = server.address()
  return {
    baseUrl: `http://127.0.0.1:${addr.port}`,
    close: () => new Promise(res => server.close(() => res())),
  }
}

class CdpClient {
  constructor(wsUrl) {
    this.wsUrl = wsUrl
    this.nextId = 1
    this.pending = new Map()
    this.listeners = new Map()
    this.ws = null
  }

  async connect() {
    await new Promise((resolveConn, rejectConn) => {
      const ws = new WebSocket(this.wsUrl)
      this.ws = ws
      const timer = setTimeout(() => {
        rejectConn(new Error('Timed out connecting to DevTools WebSocket'))
      }, 10000)
      ws.addEventListener('open', () => {
        clearTimeout(timer)
        resolveConn()
      })
      ws.addEventListener('error', err => {
        clearTimeout(timer)
        rejectConn(err?.error || new Error('DevTools WebSocket error'))
      })
      ws.addEventListener('message', event => {
        let msg
        try {
          msg = JSON.parse(typeof event.data === 'string' ? event.data : event.data.toString())
        } catch {
          return
        }
        if (msg.id && this.pending.has(msg.id)) {
          const { resolve: res, reject: rej } = this.pending.get(msg.id)
          this.pending.delete(msg.id)
          if (msg.error) {
            rej(new Error(msg.error.message || 'CDP error'))
          } else {
            res(msg.result || {})
          }
          return
        }
        if (msg.method) {
          const handlers = this.listeners.get(msg.method)
          if (handlers) {
            for (const fn of handlers) {
              try {
                fn(msg.params || {}, msg.sessionId)
              } catch {
                // ignore listener error
              }
            }
          }
        }
      })
    })
  }

  on(method, fn) {
    if (!this.listeners.has(method)) {
      this.listeners.set(method, new Set())
    }
    this.listeners.get(method).add(fn)
    return () => this.listeners.get(method)?.delete(fn)
  }

  send(method, params = {}, sessionId = undefined, timeoutMs = 15000) {
    return new Promise((resolveSend, rejectSend) => {
      const id = this.nextId++
      const timer = setTimeout(() => {
        this.pending.delete(id)
        rejectSend(new Error(`CDP timeout for ${method}`))
      }, timeoutMs)
      this.pending.set(id, {
        resolve: value => {
          clearTimeout(timer)
          resolveSend(value)
        },
        reject: err => {
          clearTimeout(timer)
          rejectSend(err)
        },
      })
      const payload = sessionId ? { id, method, params, sessionId } : { id, method, params }
      this.ws.send(JSON.stringify(payload))
    })
  }

  close() {
    try {
      this.ws?.close()
    } catch {
      // ignore
    }
  }
}

async function launchBrowser(browserBin) {
  const userDataDir = mkdtempSync(join(tmpdir(), 'shiftwork-cdp-'))
  const args = [
    '--headless',
    '--no-sandbox',
    '--disable-gpu',
    '--disable-dev-shm-usage',
    '--remote-allow-origins=*',
    '--remote-debugging-port=0',
    `--user-data-dir=${userDataDir}`,
    'about:blank',
  ]
  const proc = spawn(browserBin, args, {
    stdio: ['ignore', 'pipe', 'pipe'],
    detached: true,
  })

  const wsUrl = await new Promise((resolveUrl, rejectUrl) => {
    let stderrBuf = ''
    const timer = setTimeout(() => {
      rejectUrl(new Error(`Timed out waiting for headless browser DevTools port. stderr=${stderrBuf.slice(0, 500)}`))
    }, 12000)
    const onData = chunk => {
      stderrBuf += chunk.toString('utf8')
      const match = stderrBuf.match(/DevTools listening on (ws:\/\/[^\s]+)/)
      if (match) {
        clearTimeout(timer)
        resolveUrl(match[1])
      }
    }
    proc.stderr.on('data', onData)
    proc.once('error', err => {
      clearTimeout(timer)
      rejectUrl(err)
    })
    proc.once('exit', code => {
      clearTimeout(timer)
      rejectUrl(new Error(`Headless browser exited early (${code}). stderr=${stderrBuf.slice(0, 500)}`))
    })
  })

  return {
    wsUrl,
    cleanup: () => {
      try {
        process.kill(-proc.pid, 'SIGKILL')
      } catch {
        try {
          proc.kill('SIGKILL')
        } catch {
          // ignore
        }
      }
      try {
        rmSync(userDataDir, { recursive: true, force: true })
      } catch {
        // ignore
      }
    },
  }
}

export async function runWebPreviewVerification({
  workDir = process.cwd(),
  entryPath = 'index.html',
  routes = ['/'],
  viewports = DEFAULT_VIEWPORTS,
  waitMs = 350,
} = {}) {
  const browserBin = findHeadlessBrowserBinary()
  if (!browserBin) {
    return {
      status: 'FAILED',
      entryPath,
      routes: Array.isArray(routes) && routes.length ? routes : ['/'],
      checks: [],
      consoleErrorCount: 0,
      pageErrorCount: 0,
      failedAssetCount: 0,
      brokenImageCount: 0,
      overflowCount: 0,
      summary: 'Headless Chromium binary not found (set SHIFTWORK_BROWSER_BIN or install Playwright Chromium).',
      screenshots: [],
    }
  }

  const normalizedRoutes = (Array.isArray(routes) && routes.length ? routes : ['/'])
    .slice(0, 5)
    .map(r => (String(r || '/').startsWith('/') ? String(r || '/') : '/' + String(r)))

  const server = await startStaticPreviewServer(workDir, entryPath)
  let browser = null
  let cdp = null

  try {
    browser = await launchBrowser(browserBin)
    cdp = new CdpClient(browser.wsUrl)
    await cdp.connect()

    const { targetId } = await cdp.send('Target.createTarget', { url: 'about:blank' })
    const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: true })
    await cdp.send('Page.enable', {}, sessionId)
    await cdp.send('Runtime.enable', {}, sessionId)
    await cdp.send('Network.enable', {}, sessionId)
    await cdp.send('Log.enable', {}, sessionId)

    const checks = []
    const screenshots = []

    for (const route of normalizedRoutes) {
      const targetUrl = server.baseUrl + route
      for (const vp of viewports) {
        await cdp.send('Emulation.setDeviceMetricsOverride', {
          width: vp.width,
          height: vp.height,
          deviceScaleFactor: vp.deviceScaleFactor || 1,
          mobile: Boolean(vp.mobile),
        }, sessionId)

        let mainStatus = 0
        const consoleErrors = []
        const pageErrors = []
        const failedAssets = []

        const offConsole = cdp.on('Runtime.consoleAPICalled', (params, sid) => {
          if (sid !== sessionId) return
          if (params.type === 'error') {
            const text = (params.args || []).map(a => a.value ?? a.description ?? '').join(' ').trim()
            consoleErrors.push(text || 'console.error')
          }
        })
        const offLog = cdp.on('Log.entryAdded', (params, sid) => {
          if (sid !== sessionId) return
          const entry = params.entry
          if (entry && entry.level === 'error') {
            consoleErrors.push(entry.text || 'Log error')
          }
        })
        const offException = cdp.on('Runtime.exceptionThrown', (params, sid) => {
          if (sid !== sessionId) return
          const ex = params.exceptionDetails || {}
          pageErrors.push(ex.exception?.description || ex.text || 'Uncaught exception')
        })
        const offResp = cdp.on('Network.responseReceived', (params, sid) => {
          if (sid !== sessionId) return
          const resp = params.response || {}
          if (params.type === 'Document' && resp.url === targetUrl && mainStatus === 0) {
            mainStatus = resp.status || 0
          } else if ((resp.status || 0) >= 400) {
            failedAssets.push(`${resp.status} ${resp.url}`)
          }
        })
        const offFail = cdp.on('Network.loadingFailed', (params, sid) => {
          if (sid !== sessionId) return
          failedAssets.push(`${params.errorText || 'FAILED'} (${params.type || 'resource'})`)
        })

        try {
          const loaded = new Promise(resolveLoad => {
            const offLoad = cdp.on('Page.loadEventFired', (_, sid) => {
              if (sid === sessionId) {
                offLoad()
                resolveLoad()
              }
            })
            setTimeout(() => {
              offLoad()
              resolveLoad()
            }, 8000)
          })

          await cdp.send('Page.navigate', { url: targetUrl }, sessionId)
          await loaded
          await new Promise(r => setTimeout(r, Math.max(100, Math.min(waitMs, 3000))))

          const evalRes = await cdp.send('Runtime.evaluate', {
            expression: `(() => {
              const docEl = document.documentElement;
              const scrollWidth = docEl ? docEl.scrollWidth : 0;
              const innerWidth = window.innerWidth || 0;
              const brokenImages = Array.from(document.images || [])
                .filter(img => !img.complete || img.naturalWidth === 0)
                .map(img => img.getAttribute('src') || '(no src)');
              return {
                scrollWidth,
                innerWidth,
                horizontalOverflow: scrollWidth > innerWidth + 1,
                brokenImageCount: brokenImages.length,
                brokenImages,
              };
            })()`,
            returnByValue: true,
          }, sessionId)

          const metrics = evalRes?.result?.value || {}
          const shotRes = await cdp.send('Page.captureScreenshot', { format: 'png' }, sessionId)
          const pngBase64 = shotRes?.data || ''
          const brokenImageCount = Number(metrics.brokenImageCount || 0)
          const horizontalOverflow = Boolean(metrics.horizontalOverflow)
          const passed = mainStatus >= 200
            && mainStatus < 400
            && consoleErrors.length === 0
            && pageErrors.length === 0
            && failedAssets.length === 0
            && brokenImageCount === 0
            && !horizontalOverflow

          checks.push({
            route,
            viewport: vp.name,
            width: vp.width,
            height: vp.height,
            httpStatus: mainStatus,
            passed,
            consoleErrorCount: consoleErrors.length,
            pageErrorCount: pageErrors.length,
            failedAssetCount: failedAssets.length,
            brokenImageCount,
            horizontalOverflow,
            scrollWidth: Number(metrics.scrollWidth || 0),
            innerWidth: Number(metrics.innerWidth || 0),
            consoleErrors: consoleErrors.slice(0, 20),
            pageErrors: pageErrors.slice(0, 20),
            failedAssets: failedAssets.slice(0, 20),
          })
          screenshots.push({
            route,
            viewport: vp.name,
            contentType: 'image/png',
            base64: pngBase64,
          })
        } finally {
          offConsole()
          offLog()
          offException()
          offResp()
          offFail()
        }
      }
    }

    const consoleErrorCount = checks.reduce((s, c) => s + c.consoleErrorCount, 0)
    const pageErrorCount = checks.reduce((s, c) => s + c.pageErrorCount, 0)
    const failedAssetCount = checks.reduce((s, c) => s + c.failedAssetCount, 0)
    const brokenImageCount = checks.reduce((s, c) => s + c.brokenImageCount, 0)
    const overflowCount = checks.filter(c => c.horizontalOverflow).length
    const allPassed = checks.length > 0 && checks.every(c => c.passed)

    const summary = allPassed
      ? `Passed ${checks.length} browser checks across ${normalizedRoutes.length} route(s) (desktop + mobile) with 0 errors.`
      : `Failed browser verification: ${consoleErrorCount} console errors, ${pageErrorCount} page errors, ${failedAssetCount} failed assets, ${brokenImageCount} broken images, ${overflowCount} horizontal overflows.`

    return {
      status: allPassed ? 'PASSED' : 'FAILED',
      entryPath,
      routes: normalizedRoutes,
      checks,
      consoleErrorCount,
      pageErrorCount,
      failedAssetCount,
      brokenImageCount,
      overflowCount,
      summary,
      screenshots,
    }
  } finally {
    cdp?.close()
    browser?.cleanup()
    await server.close().catch(() => {})
  }
}
