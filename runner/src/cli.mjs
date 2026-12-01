#!/usr/bin/env node
import { createInterface } from 'node:readline/promises'
import { hostname, platform, release } from 'node:os'
import { parseArgs } from 'node:util'
import { apiOrigin, configPath, pair, protocol, readConfig, saveConfig } from './protocol.mjs'
import { detectProviders } from './providers.mjs'
import { work } from './worker.mjs'

const [command, ...args] = process.argv.slice(2)
const cliVersion = '0.1.0'

async function inputCode() {
  if (!process.stdin.isTTY) throw new Error('Pair interactively or provide a pairing code with --code.')
  const reader = createInterface({ input: process.stdin, output: process.stdout })
  try {
    return (await reader.question('Pairing code: ')).trim()
  } finally {
    reader.close()
  }
}

async function main() {
  if (!command || command === '--help') {
    console.log('Usage: shiftwork-runner pair [--url ORIGIN] [--code CODE] [--name NAME] | shiftwork-runner run')
    return
  }
  const file = configPath()
  if (command === 'pair') {
    const { values } = parseArgs({ args, options: {
      url: { type: 'string' }, code: { type: 'string' }, name: { type: 'string' },
    } })
    const origin = apiOrigin(values.url || process.env.SHIFTWORK_API_URL || 'http://127.0.0.1:8080')
    const name = (values.name || hostname()).trim().slice(0, 120)
    const code = values.code || await inputCode()
    const config = await pair(origin, code, { name, hostname: hostname().slice(0, 255),
      osLabel: (platform() + ' ' + release()).slice(0, 60), cliVersion, ...detectProviders() })
    await saveConfig(file, config)
    console.log('Device paired. Start the runner with the run command.')
    return
  }
  if (command !== 'run' || args.length) throw new Error('Use pair or run. See --help.')
  const config = await readConfig(file)
  if (Date.parse(config.expiresAt) <= Date.now()) throw new Error('Runner credentials expired. Pair this device again.')
  const device = { cliVersion, ...detectProviders() }
  const stop = new AbortController()
  const shutdown = () => stop.abort()
  process.once('SIGINT', shutdown)
  process.once('SIGTERM', shutdown)
  try {
    console.log('Shiftwork runner started.')
    await work(protocol(config.origin, config.runnerToken), device, stop.signal, { warn: message => console.warn(message) })
  } finally {
    process.removeListener('SIGINT', shutdown)
    process.removeListener('SIGTERM', shutdown)
  }
}

try {
  await main()
} catch (error) {
  // Avoid echoing invalid URLs, credentials, file contents or provider request bodies.
  if (error.code === 'ENOENT') console.error('Pair this device first.')
  else if (error instanceof SyntaxError || error instanceof TypeError || error.code?.startsWith('ERR_PARSE_ARGS')) console.error('Invalid runner configuration or arguments.')
  else console.error(error.message)
  process.exitCode = 1
}
