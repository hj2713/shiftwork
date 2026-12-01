import type { Agent } from './types'

const palettes = [
  ['#eadcf6', '#6d4092', '#fbc87c'],
  ['#fce6c5', '#934128', '#e79355'],
  ['#dcebed', '#2a5669', '#e8ba6c'],
  ['#e8eed7', '#4f6339', '#e7ae8a'],
]

export function AgentAvatar({ agent, size = 52 }: {
  agent: Pick<Agent, 'id' | 'characterVersion' | 'paletteId'>; size?: number
}) {
  const key = JSON.stringify([agent.characterVersion, agent.paletteId, agent.id])
  let hash = 2166136261
  for (let i = 0; i < key.length; i++) hash = Math.imul(hash ^ key.charCodeAt(i), 16777619)
  const [ground, ink, accent] = palettes[(hash >>> 0) % palettes.length]
  const shoulders = (hash >>> 10) % 4 + 16
  const eyeHeight = (hash >>> 14) % 4 + 27
  return <svg className="agent-avatar" width={size} height={size} viewBox="0 0 56 56" aria-hidden="true">
    <rect width="56" height="56" rx="14" fill={ground} />
    <path d={`M${28 - shoulders} 56v-3a${shoulders} 17 0 1 1 ${2 * shoulders} 0v3Z`} fill={ink} />
    <rect x="14" y="17" width="28" height="24" rx={(hash >>> 8) % 6 + 6} fill={accent} />
    <path d={(hash & 4) ? 'M14 23q1-12 14-12t14 12Z' : 'M12 23l5-13h22l5 13Z'} fill={ink} />
    <circle cx="23" cy={eyeHeight} r="1.8" fill={ink} />
    <circle cx="33" cy={eyeHeight} r="1.8" fill={ink} />
    <path d="M24.8 34q3.2 3 6.4 0" fill="none" stroke={ink} strokeWidth="1.5" strokeLinecap="round" />
  </svg>
}
