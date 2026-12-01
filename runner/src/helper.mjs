import { createServer } from 'node:http'
import { randomBytes } from 'node:crypto'
import { spawn } from 'node:child_process'
import { hostname, platform } from 'node:os'
import { dirname, join } from 'node:path'
import { mkdir } from 'node:fs/promises'
import { configPath, pair, protocol, readConfig, saveConfig } from './protocol.mjs'
import { codexCredentialArgs, codexEnvironment, detectProviders, executeRun } from './providers.mjs'
import { work } from './worker.mjs'

const prefix = '/' + randomBytes(32).toString('hex')
const api = 'http://127.0.0.1:8080'
const file = join(dirname(configPath()), 'helper-runner.json')
const device = { name: hostname().slice(0, 120), hostname: hostname().slice(0, 255), osLabel: platform(), cliVersion: '0.1.0' }
const stop = new AbortController()
const idPattern = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i
let config = await readConfig(file).catch(error => {
  if (error.code === 'ENOENT') return null
  throw error
})
if (config && Date.parse(config.expiresAt) <= Date.now()) config = null
let state = config ? 'Paired. Sign in to enable ChatGPT on this device.' : 'Pair this device with Shiftwork.'
let busy = false
let online = false

function environment() {
  if (!config || !idPattern.test(config.runnerId)) throw new Error('Invalid runner ID')
  return { ...codexEnvironment(process.env), CODEX_HOME: join(dirname(file), 'codex', config.runnerId),
    SHIFTWORK_CODEX_KEYRING: '1' }
}

function signedIn(env) {
  return detectProviders(env).supportedAuthKinds.includes('LOCAL_CHATGPT_SUBSCRIPTION')
}

function start(env) {
  if (online) return
  online = true
  state = 'ChatGPT is connected. Return to Shiftwork and save a personal Local ChatGPT subscription connection.'
  void work(protocol(config.origin, config.runnerToken),
    { cliVersion: device.cliVersion, detectedProviders: ['OPENAI'], supportedAuthKinds: ['LOCAL_CHATGPT_SUBSCRIPTION'] },
    stop.signal, { execute: (run, signal, opts) => executeRun(run, signal, { env, ...opts }) }).catch(() => {
      config = null
      state = 'Runner credentials expired or were revoked. Pair this device again.'
    }).finally(() => { online = false })
}

async function signIn() {
  const env = environment()
  await mkdir(env.CODEX_HOME, { recursive: true, mode: 0o700 })
  if (!signedIn(env)) {
    state = 'Complete sign-in in the OpenAI browser tab.'
    const child = spawn('codex', ['login', ...codexCredentialArgs(env)], {
      env: codexEnvironment(env), stdio: 'ignore', signal: AbortSignal.any([stop.signal, AbortSignal.timeout(300000)]),
    })
    const code = await new Promise((resolve, reject) => {
      child.once('error', reject)
      child.once('close', resolve)
    })
    if (code !== 0 || !signedIn(env)) throw new Error('Sign-in failed')
  }
  start(env)
}

async function formBody(request) {
  let raw = ''
  for await (const chunk of request) {
    raw += chunk
    if (raw.length > 1024) throw new Error('Invalid form')
  }
  return new URLSearchParams(raw)
}

function page() {
  const form = !config
    ? '<form method="post"><label>Pairing code<input name="code" required maxlength="47" autocomplete="off"></label><button>Pair device</button></form>'
    : !online && !busy ? '<form method="post"><button>Connect ChatGPT</button></form>'
      : online ? '<form method="post"><button name="action" value="stop">Stop helper</button></form>' : ''
  return `<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
    <title>Shiftwork Helper</title><style>body{font:16px system-ui;margin:0;background:#f8f6f3;color:#211d24}main{max-width:34rem;margin:12vh auto;padding:1.5rem}form,label{display:grid;gap:.65rem}button,input{font:inherit;padding:.65rem;border:1px solid #817689;border-radius:.5rem}button{background:#352442;color:white;width:fit-content}</style>
    <main><h1>Shiftwork Helper</h1><p role="status">${state}</p>${form}
    ${busy ? '<p><a href="">Check sign-in status</a></p><meta http-equiv="refresh" content="3">' : ''}
    </main></html>`
}

const server = createServer(async (request, response) => {
  const origin = 'http://127.0.0.1:' + server.address().port
  response.setHeader('Cache-Control', 'no-store')
  response.setHeader('Referrer-Policy', 'no-referrer')
  response.setHeader('Content-Security-Policy', "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
  if (request.headers.host !== new URL(origin).host || request.url !== prefix) return response.writeHead(404).end()
  if (request.method === 'GET') return response.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' }).end(page())
  if (request.method !== 'POST' || request.headers.origin !== origin) return response.writeHead(403).end()
  if (online) {
    if ((await formBody(request).catch(() => new URLSearchParams())).get('action') === 'stop') {
      stop.abort()
      response.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' }).end('Shiftwork Helper stopped.')
      server.close()
      return
    }
    return response.writeHead(303, { Location: prefix }).end()
  }
  if (busy) return response.writeHead(303, { Location: prefix }).end()
  busy = true
  try {
    if (!config) {
      const form = await formBody(request)
      const paired = await pair(api, form.get('code'), { ...device, detectedProviders: [], supportedAuthKinds: [] })
      await saveConfig(file, paired)
      config = paired
      state = 'Device paired. Connect ChatGPT to continue.'
      busy = false
    } else {
      state = 'Opening OpenAI sign-in…'
      void signIn().catch(() => {
        state = 'ChatGPT sign-in did not finish. Verify Codex and your device credential store, then try again.'
      }).finally(() => { busy = false })
    }
  } catch {
    state = 'Pairing did not finish. Start local Shiftwork and generate a fresh pairing code.'
    busy = false
  }
  response.writeHead(303, { Location: prefix }).end()
})

server.listen(0, '127.0.0.1', () => {
  const browser = spawn('/usr/bin/open', ['http://127.0.0.1:' + server.address().port + prefix], { stdio: 'ignore' })
  browser.on('error', () => { server.close(); process.exitCode = 1 })
  if (config && signedIn(environment())) start(environment())
})
for (const event of ['SIGINT', 'SIGTERM']) process.once(event, () => { stop.abort(); server.close() })
