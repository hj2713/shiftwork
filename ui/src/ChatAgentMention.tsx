import { Fragment, type ReactNode } from 'react'
import { AgentAvatar } from './AgentAvatar'
import { memberMentionSlug } from './TaskHelpers'
import type { ChatParticipantAgent, CompanyMember } from './types'

const mentionPattern = /(^|[^\p{L}\p{N}_])@([\p{L}\p{N}_-]+)/gu

export function renderActorMentions(
  text: string,
  agents: ChatParticipantAgent[],
  members: CompanyMember[] = [],
): ReactNode {
  const agentsBySlug = new Map(agents.map((agent) => [agent.slug.toLowerCase(), agent]))
  const membersBySlug = new Map(members.map((member) => [memberMentionSlug(member), member]))
  const parts: ReactNode[] = []
  let previousEnd = 0
  for (const match of text.matchAll(mentionPattern)) {
    const token = match[2].toLowerCase()
    const agent = agentsBySlug.get(token)
    const member = agent ? undefined : membersBySlug.get(token)
    if ((!agent && !member) || match.index === undefined) continue
    const start = match.index + match[1].length
    if (start > previousEnd) parts.push(text.slice(previousEnd, start))
    if (agent) {
      parts.push(
        <span className="chat-agent-mention" aria-label={`Mentioned agent ${agent.name}`} key={`${start}-${agent.id}`}>
          <AgentAvatar size={18} agent={{ id: agent.id, characterVersion: agent.avatarCharacterVersion, paletteId: agent.avatarPaletteId }} />
          <span>@{agent.name}</span>
        </span>,
      )
    } else if (member) {
      parts.push(
        <span className="chat-agent-mention task-user-mention" aria-label={`Mentioned person ${member.displayName}`} key={`${start}-${member.userId}`}>
          <span>@{member.displayName}</span>
        </span>,
      )
    }
    previousEnd = start + match[0].length - match[1].length
  }
  if (previousEnd < text.length) parts.push(text.slice(previousEnd))
  return parts.length ? <Fragment>{parts}</Fragment> : text
}

export function renderAgentMentions(text: string, agents: ChatParticipantAgent[]): ReactNode {
  return renderActorMentions(text, agents)
}
