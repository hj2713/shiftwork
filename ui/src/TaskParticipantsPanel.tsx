import { useMemo, useState } from 'react'
import { AgentAvatar } from './AgentAvatar'
import { addTaskParticipant, removeTaskParticipant } from './api'
import {
  actorTypeLabel, initialsFor, isEndpointUnavailable, participantRoles, resolveTaskAssignee,
} from './TaskHelpers'
import type {
  Agent, CompanyMember, TaskDetail, TaskParticipant, TaskParticipantActorType, TaskParticipantRole,
} from './types'
import { ActionError, Badge, labelFor, useAction } from './WorkspaceControls'

function rolePluralLabel(role: TaskParticipantRole): string {
  switch (role) {
    case 'COLLABORATOR': return 'Collaborators'
    case 'REVIEWER': return 'Reviewers'
    case 'WATCHER': return 'Watchers'
  }
}

export function ActorGlyph({
  type,
  name,
  agentId,
  characterVersion,
  paletteId,
  size = 24,
}: {
  type: 'USER' | 'AGENT' | 'SYSTEM' | 'RUNNER'
  name: string
  agentId?: string | null
  characterVersion?: string | null
  paletteId?: string | null
  size?: number
}) {
  if (type === 'AGENT' && agentId) {
    return (
      <AgentAvatar
        agent={{
          id: agentId,
          characterVersion: characterVersion ?? '1',
          paletteId: paletteId ?? 'default',
        }}
        size={size}
      />
    )
  }
  const label = type === 'SYSTEM' ? 'SY' : type === 'RUNNER' ? 'RN' : initialsFor(name)
  return (
    <span
      className={`task-actor-glyph task-actor-glyph--${type.toLowerCase()}`}
      style={{ width: size, height: size }}
      aria-hidden="true"
    >
      {label}
    </span>
  )
}

export function TaskParticipantsPanel({
  token,
  companyId,
  task,
  agents,
  members,
  onChanged,
}: {
  token: string
  companyId: string
  task: TaskDetail
  agents: Agent[]
  members: CompanyMember[]
  onChanged: () => void
}) {
  const action = useAction()
  const [role, setRole] = useState<TaskParticipantRole>('COLLABORATOR')
  const [actorValue, setActorValue] = useState('')
  const [unavailable, setUnavailable] = useState(false)

  const safeAgents = Array.isArray(agents) ? agents : []
  const safeMembers = Array.isArray(members) ? members : []
  const assignee = resolveTaskAssignee(task)
  const assignedAgent = assignee.type === 'AGENT' && assignee.id
    ? safeAgents.find((item) => item.id === assignee.id)
    : undefined
  const participants = Array.isArray(task.participants) ? task.participants : []

  const existingKeys = useMemo(() => {
    const keys = new Set<string>()
    for (const p of participants) {
      const id = p.participantType === 'USER' ? p.userId : p.agentId
      if (id) keys.add(`${p.role}:${p.participantType}:${id}`)
    }
    return keys
  }, [participants])

  const availableMembers = safeMembers.filter((m) => !existingKeys.has(`${role}:USER:${m.userId}`))
  const availableAgents = safeAgents.filter(
    (a) => a.status !== 'ARCHIVED' && !existingKeys.has(`${role}:AGENT:${a.id}`),
  )

  function handleAdd(event: React.FormEvent) {
    event.preventDefault()
    if (!actorValue) {
      action.setMessage('Choose a person or agent to add.')
      return
    }
    const [kind, id] = actorValue.split(':', 2) as [TaskParticipantActorType, string]
    if (!id || (kind !== 'USER' && kind !== 'AGENT')) return

    void action.run(async () => {
      try {
        await addTaskParticipant(token, companyId, task.id, {
          participantType: kind,
          ...(kind === 'USER' ? { userId: id } : { agentId: id }),
          role,
        })
        setActorValue('')
        setUnavailable(false)
        onChanged()
      } catch (error) {
        if (isEndpointUnavailable(error)) {
          setUnavailable(true)
          return
        }
        throw error
      }
    })
  }

  function handleRemove(participant: TaskParticipant) {
    void action.run(async () => {
      try {
        await removeTaskParticipant(token, companyId, task.id, participant.id)
        onChanged()
      } catch (error) {
        if (isEndpointUnavailable(error)) {
          setUnavailable(true)
          return
        }
        throw error
      }
    })
  }

  return (
    <aside className="work-panel work-stack task-participants-panel" aria-label="People and agents">
      <div className="work-heading">
        <h2>People &amp; agents</h2>
      </div>

      <div className="task-participant-group">
        <p className="work-meta task-group-label">Primary assignee</p>
        {assignee.type === 'NONE' ? (
          <p className="work-meta">Unassigned</p>
        ) : (
          <div className="task-actor-row">
            <ActorGlyph
              type={assignee.type}
              name={assignee.name}
              agentId={assignee.type === 'AGENT' ? assignee.id : null}
              characterVersion={assignedAgent?.characterVersion}
              paletteId={assignedAgent?.paletteId}
              size={28}
            />
            <div className="task-actor-row__info">
              <strong>{assignee.name}</strong>
              <span className="work-meta">{actorTypeLabel(assignee.type)}</span>
            </div>
            {assignedAgent && <Badge value={labelFor(assignedAgent.status)} />}
          </div>
        )}
      </div>

      {participantRoles.map((groupRole) => {
        const items = participants.filter((p) => p.role === groupRole)
        return (
          <div key={groupRole} className="task-participant-group">
            <p className="work-meta task-group-label">{rolePluralLabel(groupRole)}</p>
            {items.length === 0 ? (
              <p className="work-meta">None yet</p>
            ) : (
              <ul className="task-participant-list">
                {items.map((item) => {
                  const agentMatch = item.participantType === 'AGENT' && item.agentId
                    ? safeAgents.find((a) => a.id === item.agentId)
                    : undefined
                  return (
                    <li key={item.id} className="task-participant-item">
                      <div className="task-actor-row">
                        <ActorGlyph
                          type={item.participantType}
                          name={item.displayName}
                          agentId={item.agentId}
                          characterVersion={item.avatarCharacterVersion ?? agentMatch?.characterVersion}
                          paletteId={item.avatarPaletteId ?? agentMatch?.paletteId}
                          size={24}
                        />
                        <div className="task-actor-row__info">
                          <span>{item.displayName}</span>
                          <span className="work-meta">{actorTypeLabel(item.participantType)}</span>
                        </div>
                      </div>
                      <button
                        type="button"
                        className="text-button task-remove-btn"
                        disabled={action.busy}
                        aria-label={`Remove ${item.displayName} from ${rolePluralLabel(groupRole)}`}
                        onClick={() => handleRemove(item)}
                      >
                        Remove
                      </button>
                    </li>
                  )
                })}
              </ul>
            )}
          </div>
        )
      })}

      <form className="work-form task-participant-form" onSubmit={handleAdd}>
        <div className="task-participant-form__fields">
          <label>
            Role
            <select
              value={role}
              onChange={(event) => {
                setRole(event.target.value as TaskParticipantRole)
                setActorValue('')
              }}
            >
              {participantRoles.map((r) => (
                <option key={r} value={r}>{labelFor(r)}</option>
              ))}
            </select>
          </label>
          <label>
            Person or agent
            <select value={actorValue} onChange={(event) => setActorValue(event.target.value)}>
              <option value="">Choose participant…</option>
              {availableMembers.length > 0 && (
                <optgroup label="People">
                  {availableMembers.map((m) => (
                    <option key={`USER:${m.userId}`} value={`USER:${m.userId}`}>
                      {m.displayName}
                    </option>
                  ))}
                </optgroup>
              )}
              {availableAgents.length > 0 && (
                <optgroup label="Agents">
                  {availableAgents.map((a) => (
                    <option key={`AGENT:${a.id}`} value={`AGENT:${a.id}`}>
                      {a.name} ({labelFor(a.status)})
                    </option>
                  ))}
                </optgroup>
              )}
            </select>
          </label>
        </div>
        <button type="submit" className="action-button" disabled={action.busy || (!availableMembers.length && !availableAgents.length)}>
          Add participant
        </button>
        {unavailable && (
          <p className="work-meta" role="status">
            Participant saving will activate once the backend task update is running.
          </p>
        )}
        <ActionError message={action.message} />
      </form>
    </aside>
  )
}
