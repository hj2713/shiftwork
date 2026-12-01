import type { AiConnection, ConnectionAuthKind, ConnectionHealth, TaskRun } from './types'

export function isPairedSubscription(kind: ConnectionAuthKind | null | undefined) {
  return kind === 'LOCAL_CHATGPT_SUBSCRIPTION' || kind === 'LOCAL_CLAUDE_SUBSCRIPTION' || kind === 'LOCAL_ANTIGRAVITY_SUBSCRIPTION'
}

export function connectionModeLabel(kind: ConnectionAuthKind, paired: boolean) {
  switch (kind) {
    case 'LOCAL_CHATGPT_SUBSCRIPTION':
    case 'LOCAL_CLAUDE_SUBSCRIPTION':
    case 'LOCAL_ANTIGRAVITY_SUBSCRIPTION':
      return paired === true ? 'Paired local subscription' : 'Local subscription'
    case 'LOCAL_API_KEY': return 'Local API key'
    case 'SERVER_API_KEY': return 'Server API key'
    case 'CLOUD_SIWC_OAUTH': return 'Cloud ChatGPT subscription'
    case 'MANUAL_HANDOFF': return 'Manual handoff'
  }
}

export function runAuthModeLabel(run: TaskRun) {
  if (!run.authKind || run.status === 'QUEUED_NO_CONNECTION') return undefined
  return connectionModeLabel(run.authKind, Boolean(run.runnerName))
}

export function reauthorizationHint(connection: Pick<AiConnection, 'authKind' | 'runnerId'>, canReconnect: boolean) {
  switch (connection.authKind) {
    case 'SERVER_API_KEY': return 'Rotate the API key, then verify the connection.'
    case 'CLOUD_SIWC_OAUTH': return canReconnect
      ? 'Reconnect to ChatGPT to use this connection again.'
      : 'ChatGPT sign-in is currently unavailable. Choose another connection or try again when sign-in is available.'
    case 'LOCAL_CHATGPT_SUBSCRIPTION':
    case 'LOCAL_CLAUDE_SUBSCRIPTION':
    case 'LOCAL_ANTIGRAVITY_SUBSCRIPTION':
      return connection.runnerId
        ? 'Sign in to the provider again on the paired runner, then verify this connection.'
        : 'Add a connection with a fresh provider sign-in and update any agents pinned here.'
    case 'LOCAL_API_KEY':
      return 'Update the provider key on the paired runner, then verify this connection.'
    case 'MANUAL_HANDOFF': return 'Choose an active connection for automated runs.'
  }
}

export const connectionVerificationFeedback: Record<ConnectionHealth, string> = {
  HEALTHY: 'Connection verified.',
  NEEDS_REAUTH: 'The connection needs reauthorization.',
  OFFLINE: 'No eligible runner is online.',
  RATE_LIMITED: 'The provider is rate limited. Try again later.',
  DISABLED: 'This connection is disabled.',
  UNVERIFIED: 'The connection could not be verified.',
}
