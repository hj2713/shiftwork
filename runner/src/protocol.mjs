import { mkdir, open, rename, rm } from 'node:fs/promises'
import { constants } from 'node:fs'
import { dirname, join } from 'node:path'
import { homedir } from 'node:os'
import { randomUUID } from 'node:crypto'

const runnerToken = /^swr_[A-Za-z0-9_-]{43}$/
const pairingToken = /^swp_[A-Za-z0-9_-]{43}$/

export function apiOrigin(input) {
  const url = new URL(input)
  const loopback = ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname)
  if (!(url.protocol === 'https:' || (url.protocol === 'http:' && loopback))
    || url.username || url.password || url.pathname !== '/' || url.search || url.hash) {
    throw new Error('Set the Shiftwork API to an HTTPS origin or a loopback HTTP origin.')
  }
  return url.origin
}

export function configPath(env = process.env) {
  return join(env.XDG_CONFIG_HOME || join(homedir(), '.config'), 'shiftwork', 'runner.json')
}

export async function readConfig(filename) {
  const file = await open(filename, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0))
  try {
    const stat = await file.stat()
    if (!stat.isFile() || stat.size > 4096 || (process.platform !== 'win32' && (stat.mode & 0o077) !== 0)) {
      throw new Error('Runner credential file must be a private regular file.')
    }
    const config = JSON.parse(await file.readFile('utf8'))
    if (!runnerToken.test(config.runnerToken) || typeof config.runnerId !== 'string' || !Number.isFinite(Date.parse(config.expiresAt))) {
      throw new Error('Runner credential file is invalid. Pair this device again.')
    }
    return { ...config, origin: apiOrigin(config.origin) }
  } finally {
    await file.close()
  }
}

export async function saveConfig(filename, data) {
  const directory = dirname(filename)
  await mkdir(directory, { recursive: true, mode: 0o700 })
  const temporary = join(directory, '.runner-' + randomUUID())
  try {
    const file = await open(temporary, 'wx', 0o600)
    try {
      await file.writeFile(JSON.stringify(data))
      await file.sync()
    } finally {
      await file.close()
    }
    await rename(temporary, filename)
  } finally {
    await rm(temporary, { force: true })
  }
}

export class ProtocolError extends Error {
  constructor(status) {
    super('Shiftwork runner request failed with HTTP ' + status + '.')
    this.status = status
  }
}

export async function pair(origin, code, device, fetchImpl) {
  if (!pairingToken.test(code)) throw new Error('Enter the pairing code from Shiftwork.')
  const reply = await protocol(origin, null, fetchImpl).post('/pair', { pairingCode: code, ...device })
  if (!runnerToken.test(reply.runnerToken) || typeof reply.runnerId !== 'string' || !Number.isFinite(Date.parse(reply.expiresAt))) {
    throw new Error('The server did not return a valid runner credential.')
  }
  return { origin: apiOrigin(origin), runnerId: reply.runnerId, runnerToken: reply.runnerToken, expiresAt: reply.expiresAt }
}

export function protocol(origin, token, fetchImpl = fetch) {
  const validatedOrigin = apiOrigin(origin)
  const base = validatedOrigin + '/api/runner'
  return {
    origin: validatedOrigin,
    async get(path) {
      const response = await fetchImpl(base + path, {
        method: 'GET',
        redirect: 'error',
        headers: { ...(token ? { Authorization: 'Bearer ' + token } : {}) },
        signal: AbortSignal.timeout(8000),
      })
      if (!response.ok) {
        await response.body?.cancel()
        throw new ProtocolError(response.status)
      }
      return response.json()
    },
    async post(path, body, { timeoutMs = 8000 } = {}) {
      const response = await fetchImpl(base + path, {
        method: 'POST',
        redirect: 'error',
        headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(timeoutMs),
      })
      if (!response.ok) {
        await response.body?.cancel()
        throw new ProtocolError(response.status)
      }
      return response.json()
    },
    async postText(path, text, { headers = {}, timeoutMs = 60000 } = {}) {
      const response = await fetchImpl(base + path, {
        method: 'POST',
        redirect: 'error',
        headers: {
          'Content-Type': 'text/plain; charset=utf-8',
          ...(token ? { Authorization: 'Bearer ' + token } : {}),
          ...headers,
        },
        body: text,
        signal: AbortSignal.timeout(timeoutMs),
      })
      if (!response.ok) {
        await response.body?.cancel()
        throw new ProtocolError(response.status)
      }
      return response.json()
    },
    async postBuffer(path, buffer, { headers = {}, timeoutMs = 60000 } = {}) {
      const response = await fetchImpl(base + path, {
        method: 'POST',
        redirect: 'error',
        headers: {
          'Content-Type': 'application/octet-stream',
          ...(token ? { Authorization: 'Bearer ' + token } : {}),
          ...headers,
        },
        body: buffer,
        signal: AbortSignal.timeout(timeoutMs),
      })
      if (!response.ok) {
        await response.body?.cancel()
        throw new ProtocolError(response.status)
      }
      return response.json()
    },
    async getBuffer(path) {
      const response = await fetchImpl(base + path, {
        method: 'GET',
        redirect: 'error',
        headers: { ...(token ? { Authorization: 'Bearer ' + token } : {}) },
        signal: AbortSignal.timeout(30000),
      })
      if (!response.ok) {
        await response.body?.cancel()
        throw new ProtocolError(response.status)
      }
      return Buffer.from(await response.arrayBuffer())
    },
  }
}
