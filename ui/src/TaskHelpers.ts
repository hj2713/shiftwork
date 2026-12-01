import type { CSSProperties } from 'react'
import { ApiError } from './api'
import type {
  Agent, AgentPermissions, AgentTaskCreationMode, ClarificationDeliveryMode, ClarificationResolverPolicy,
  CompanyMember, Profile, ProposedTaskDraft, TaskActivityItem, TaskAssigneeType, TaskBlockedReason,
  TaskContractRevision, TaskCreatorType, TaskDetail, TaskFieldSchema, TaskMissingField, TaskParticipant,
  TaskParticipantRole, TaskPendingReviewer, TaskPriority, TaskQueryFilters, TaskRelation, TaskReviewDecision,
  TaskReviewPolicy, TaskStatus, TaskSummary, TaskType, TaskUnblockDescriptor, TaskWakeupStatus,
  TaskWorkProduct, TaskWorkProductStatus, TaskWorkProductType,
} from './types'
import { labelFor } from './WorkspaceControls'

export const boardStatuses: TaskStatus[] = ['BACKLOG', 'TODO', 'IN_PROGRESS', 'IN_REVIEW', 'BLOCKED', 'DONE']
export const allTaskStatuses: TaskStatus[] = [...boardStatuses, 'CANCELLED']
export const taskPriorities: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT']
export const participantRoles: TaskParticipantRole[] = ['COLLABORATOR', 'REVIEWER', 'WATCHER']

export const labelColorOptions: Array<{ name: string; color: string }> = [
  { name: 'Slate', color: '#475569' },
  { name: 'Sage', color: '#245c43' },
  { name: 'Ocean', color: '#1d5d7a' },
  { name: 'Amber', color: '#8a5a14' },
  { name: 'Terracotta', color: '#9b3f2b' },
  { name: 'Rose', color: '#8a303f' },
]

export function isEndpointUnavailable(error: unknown): boolean {
  return error instanceof ApiError && (error.status === 404 || error.status === 405 || error.status === 501)
}

export function isFixtureOrUnavailableError(error: unknown): boolean {
  return isEndpointUnavailable(error) || (error instanceof Error && error.message.startsWith('Unhandled'))
}

export function localScheduleValue(instant?: string | null): string {
  if (!instant) return ''
  const date = new Date(instant)
  if (!Number.isFinite(date.getTime())) return ''
  return new Date(date.getTime() - date.getTimezoneOffset() * 60_000).toISOString().slice(0, 16)
}

export function isVersionConflictError(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409 && error.data?.code !== 'TASK_ALREADY_RUNNING'
}

export function normalizeLabelColor(color: string): string {
  return /^#[0-9a-fA-F]{6}$/.test(color.trim()) ? color.trim() : '#475569'
}

export function labelChipStyle(color: string): CSSProperties {
  const safe = normalizeLabelColor(color)
  return {
    '--label-color': safe,
    borderColor: `color-mix(in srgb, ${safe} 36%, transparent)`,
    backgroundColor: `color-mix(in srgb, ${safe} 11%, var(--surface))`,
    color: safe,
  } as CSSProperties
}

export function resolveTaskAssignee(
  task: Pick<TaskSummary, 'assigneeType' | 'assigneeUserId' | 'assigneeUserName' | 'assigneeDisplayName' | 'assignedAgentId' | 'assignedAgentName'>,
): { type: TaskAssigneeType; id: string | null; name: string } {
  if (task.assigneeType === 'USER' || (!task.assigneeType && task.assigneeUserId)) {
    return {
      type: 'USER',
      id: task.assigneeUserId ?? null,
      name: task.assigneeDisplayName ?? task.assigneeUserName ?? 'Team member',
    }
  }
  if (task.assigneeType === 'AGENT' || task.assignedAgentId) {
    return {
      type: 'AGENT',
      id: task.assignedAgentId ?? null,
      name: task.assigneeDisplayName ?? task.assignedAgentName ?? 'Assigned agent',
    }
  }
  return { type: 'NONE', id: null, name: 'Unassigned' }
}

export function resolveTaskCreator(
  task: Pick<TaskSummary, 'createdByType' | 'createdByLabel'>,
): { type: TaskCreatorType; label: string } {
  return {
    type: task.createdByType ?? 'USER',
    label: task.createdByLabel?.trim() || 'Owner',
  }
}

export function actorTypeLabel(type: TaskCreatorType | 'RUNNER'): string {
  switch (type) {
    case 'AGENT': return 'Agent'
    case 'SYSTEM': return 'System'
    case 'RUNNER': return 'Runner'
    default: return 'Person'
  }
}

export function formatAssigneeSelectValue(type: TaskAssigneeType, id: string | null): string {
  if (type === 'AGENT' && id) return `AGENT:${id}`
  if (type === 'USER' && id) return `USER:${id}`
  return ''
}

export function parseAssigneeSelectValue(value: string): {
  assigneeType: TaskAssigneeType
  assignedAgentId: string | null
  assigneeUserId: string | null
} {
  if (value.startsWith('AGENT:')) {
    const id = value.slice('AGENT:'.length)
    return id ? { assigneeType: 'AGENT', assignedAgentId: id, assigneeUserId: null } : { assigneeType: 'NONE', assignedAgentId: null, assigneeUserId: null }
  }
  if (value.startsWith('USER:')) {
    const id = value.slice('USER:'.length)
    return id ? { assigneeType: 'USER', assignedAgentId: null, assigneeUserId: id } : { assigneeType: 'NONE', assignedAgentId: null, assigneeUserId: null }
  }
  if (value) {
    return { assigneeType: 'AGENT', assignedAgentId: value, assigneeUserId: null }
  }
  return { assigneeType: 'NONE', assignedAgentId: null, assigneeUserId: null }
}

export function mergeCompanyMembers(members: CompanyMember[], profile?: Profile): CompanyMember[] {
  const safeMembers = Array.isArray(members) ? members : []
  if (safeMembers.length > 0) return safeMembers
  if (!profile) return []
  return [{
    userId: profile.id,
    displayName: profile.displayName?.trim() || profile.email,
    email: profile.email,
    role: 'OWNER',
  }]
}

export function initialsFor(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean)
  if (parts.length === 0) return '?'
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase()
  return `${parts[0][0]}${parts[parts.length - 1][0]}`.toUpperCase()
}

export function buildFallbackActivity(task: TaskDetail): TaskActivityItem[] {
  const creator = resolveTaskCreator(task)
  return [{
    id: `fallback-created-${task.id}`,
    seq: 1,
    actorType: creator.type,
    actorUserId: task.createdByUserId ?? null,
    actorAgentId: task.createdByAgentId ?? null,
    actorDisplayName: creator.label,
    runId: task.createdByRunId ?? null,
    actionCode: 'task.created',
    summary: `Created ${task.issueKey}`,
    changes: [],
    createdAt: task.createdAt,
  }]
}

export type AcceptanceChecklistItem = {
  text: string
  checked: boolean | null
}

export function parseAcceptanceItems(text?: string | null): AcceptanceChecklistItem[] {
  if (!text?.trim()) return []
  return text
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => {
      const checkedMatch = /^[-*]\s*\[(x|X| )\]\s*(.+)$/.exec(line)
      if (checkedMatch) {
        return { checked: checkedMatch[1].toLowerCase() === 'x', text: checkedMatch[2].trim() }
      }
      const bulletMatch = /^(?:[-*]|\d+\.)\s+(.+)$/.exec(line)
      return { checked: null, text: bulletMatch ? bulletMatch[1].trim() : line }
    })
}

export type ContractRevisionDiff = {
  field: string
  before: string
  after: string
}

export function computeContractFieldDiffs(
  previous: TaskContractRevision | undefined,
  current: TaskContractRevision,
): ContractRevisionDiff[] {
  if (!previous) return []
  const diffs: ContractRevisionDiff[] = []
  if (previous.title !== current.title) {
    diffs.push({ field: 'Title', before: previous.title, after: current.title })
  }
  if ((previous.description ?? '') !== (current.description ?? '')) {
    diffs.push({
      field: 'Description',
      before: previous.description?.trim() || 'None',
      after: current.description?.trim() || 'None',
    })
  }
  if ((previous.acceptanceCriteria ?? '') !== (current.acceptanceCriteria ?? '')) {
    diffs.push({
      field: 'Acceptance criteria',
      before: previous.acceptanceCriteria?.trim() || 'None',
      after: current.acceptanceCriteria?.trim() || 'None',
    })
  }
  const prevDocs = previous.linkedDocIds.join(', ')
  const nextDocs = current.linkedDocIds.join(', ')
  if (prevDocs !== nextDocs) {
    diffs.push({
      field: 'Linked documents',
      before: `${previous.linkedDocIds.length} linked`,
      after: `${current.linkedDocIds.length} linked`,
    })
  }
  const prevFields = previous.customFields ?? {}
  const nextFields = current.customFields ?? {}
  const allCustomKeys = new Set([...Object.keys(prevFields), ...Object.keys(nextFields)])
  for (const key of Array.from(allCustomKeys).sort()) {
    const beforeRaw = prevFields[key]
    const afterRaw = nextFields[key]
    const beforeJson = JSON.stringify(beforeRaw ?? null)
    const afterJson = JSON.stringify(afterRaw ?? null)
    if (beforeJson !== afterJson) {
      diffs.push({
        field: `Custom field · ${labelFor(key)}`,
        before: isCustomFieldPopulated(beforeRaw) ? formatCustomFieldDisplay(undefined, beforeRaw) : 'None',
        after: isCustomFieldPopulated(afterRaw) ? formatCustomFieldDisplay(undefined, afterRaw) : 'None',
      })
    }
  }
  return diffs
}

export function filterTasksClientFallback(
  tasks: TaskSummary[],
  filters: TaskQueryFilters,
  currentUserId?: string,
): TaskSummary[] {
  const q = filters.q?.trim().toLowerCase()
  return tasks.filter((task) => {
    if (filters.status && task.status !== filters.status) return false
    if (filters.priority && task.priority !== filters.priority) return false
    if (q && !task.issueKey.toLowerCase().includes(q) && !task.title.toLowerCase().includes(q)) return false

    const assignee = resolveTaskAssignee(task)
    if (filters.unassigned && assignee.type !== 'NONE') return false
    if (filters.assigneeType && assignee.type !== filters.assigneeType) return false
    const targetAgentId = filters.assignedAgentId ?? filters.agentId
    if (targetAgentId && !(assignee.type === 'AGENT' && assignee.id === targetAgentId)) return false
    if (filters.assigneeUserId && !(assignee.type === 'USER' && assignee.id === filters.assigneeUserId)) return false

    if (filters.labelId && task.labels && !task.labels.some((label) => label.id === filters.labelId)) return false
    if (filters.unreadOnly && task.hasUnreadUpdates === false) return false
    if (filters.unreadOnly && task.hasUnreadUpdates === undefined) return false

    if (filters.participantRole && task.participants && currentUserId) {
      const hasRole = task.participants.some(
        (p) => p.participantType === 'USER' && p.userId === currentUserId && p.role === filters.participantRole,
      )
      if (!hasRole) return false
    }
    if (filters.involvingMe && currentUserId && task.participants) {
      const isAssignee = assignee.type === 'USER' && assignee.id === currentUserId
      const isParticipant = task.participants.some((p) => p.participantType === 'USER' && p.userId === currentUserId)
      if (!isAssignee && !isParticipant) return false
    }
    if (filters.blocked && task.status !== 'BLOCKED') return false
    if (filters.needsClarification && !(task.pendingClarificationCount && task.pendingClarificationCount > 0) && task.blockedReason !== 'NEEDS_CLARIFICATION') {
      return false
    }
    if (filters.waitingOnMe && currentUserId) {
      const assignedToMe = assignee.type === 'USER' && assignee.id === currentUserId
      const desc = resolveTaskUnblockDescriptor(task)
      const blockedOnMe = task.status === 'BLOCKED' && desc?.waitingOnType === 'USER' && (!desc.waitingOnUserId || desc.waitingOnUserId === currentUserId)
      if (!assignedToMe && !blockedOnMe) return false
    }
    if (filters.parentTaskId && task.parentTaskId !== filters.parentTaskId) return false
    if (filters.unblockedOnly && isTaskBlockedByDependencies(task)) return false
    if (filters.readyOnly && !isTaskReadyForWork(task)) return false
    return true
  })
}

export function resolveTaskCreationMode(permissions: AgentPermissions): AgentTaskCreationMode {
  if (permissions.taskCreationMode === 'DISABLED' || permissions.taskCreationMode === 'PROPOSE_APPROVAL' || permissions.taskCreationMode === 'DIRECT') {
    return permissions.taskCreationMode
  }
  return permissions.canCreateTasks ? 'DIRECT' : 'DISABLED'
}

export function taskCreationModeLabel(mode: AgentTaskCreationMode): string {
  switch (mode) {
    case 'DISABLED': return 'Disabled'
    case 'PROPOSE_APPROVAL': return 'Require approval'
    case 'DIRECT': return 'Create directly'
  }
}

export function resolveCanAssignToAgents(permissions: AgentPermissions): boolean {
  return permissions.canAssignToAgents ?? permissions.canAssignTasksWithinCompany
}

export function resolveCanAssignToHumans(permissions: AgentPermissions): boolean {
  return permissions.canAssignToHumans ?? false
}

export function parseProposedTasksFromApproval(payloadDiffJson: unknown): ProposedTaskDraft[] {
  if (!payloadDiffJson || typeof payloadDiffJson !== 'object') return []
  const raw = payloadDiffJson as Record<string, unknown>
  const rawList = Array.isArray(raw.tasks)
    ? raw.tasks
    : Array.isArray(raw.proposedTasks)
      ? raw.proposedTasks
      : [raw.task && typeof raw.task === 'object' ? raw.task : raw]

  const result: ProposedTaskDraft[] = []
  for (const item of rawList) {
    if (!item || typeof item !== 'object') continue
    const rec = item as Record<string, unknown>
    const title = typeof rec.title === 'string' ? rec.title.trim() : ''
    if (!title) continue
    result.push({
      title,
      description: typeof rec.description === 'string' ? rec.description : null,
      priority: typeof rec.priority === 'string' ? rec.priority as TaskPriority : undefined,
      parentTaskId: typeof rec.parentTaskId === 'string' ? rec.parentTaskId : null,
      parentIssueKey: typeof rec.parentIssueKey === 'string'
        ? rec.parentIssueKey
        : (typeof rec.parentTaskKey === 'string' ? rec.parentTaskKey : null),
      assignedAgentId: typeof rec.assignedAgentId === 'string' ? rec.assignedAgentId : null,
      assignedAgentName: typeof rec.assignedAgentName === 'string' ? rec.assignedAgentName : null,
      assigneeType: typeof rec.assigneeType === 'string' ? rec.assigneeType as TaskAssigneeType : undefined,
      assigneeUserId: typeof rec.assigneeUserId === 'string' ? rec.assigneeUserId : null,
      assigneeUserName: typeof rec.assigneeUserName === 'string' ? rec.assigneeUserName : null,
      acceptanceCriteria: typeof rec.acceptanceCriteria === 'string' ? rec.acceptanceCriteria : null,
      reason: typeof rec.reason === 'string' ? rec.reason : null,
    })
  }
  return result
}

export function resolveTaskUnblockDescriptor(task?: Partial<TaskSummary & TaskDetail> | null): (TaskUnblockDescriptor & { resolvedWaitingOnLabel?: string | null }) | null {
  if (!task) return null
  const desc = task.blockedDescriptor ?? task.unblockDescriptor ?? null
  if (desc) {
    const resolvedWaitingOnLabel = desc.waitingOnLabel ?? desc.waitingOnUserName ?? desc.waitingOnAgentName ?? task.waitingOnLabel ?? null
    return {
      ...desc,
      waitingOnLabel: resolvedWaitingOnLabel,
      resolvedWaitingOnLabel,
    }
  }
  if (task.waitingOnType || task.blockedReason || task.waitingOnLabel) {
    return {
      waitingOnType: task.waitingOnType ?? 'USER',
      waitingOnUserId: task.waitingOnUserId,
      waitingOnAgentId: task.waitingOnAgentId,
      waitingOnLabel: task.waitingOnLabel,
      resolvedWaitingOnLabel: task.waitingOnLabel ?? null,
      reasonCode: task.blockedReason ?? 'NEEDS_CLARIFICATION',
    }
  }
  return null
}

export function normalizeTaskWakeupStatus(wakeup?: TaskWakeupStatus | null): (TaskWakeupStatus & { state: NonNullable<TaskWakeupStatus['state']> }) | null {
  if (!wakeup) return null
  if (wakeup.state) {
    return {
      ...wakeup,
      state: wakeup.state,
    }
  }
  const activeStatus = wakeup.activeWakeup?.status
  const eligibleAt = wakeup.throttledUntil ?? wakeup.activeWakeup?.eligibleAt ?? wakeup.eligibleAt ?? null
  let state: NonNullable<TaskWakeupStatus['state']> = 'IDLE'
  if (wakeup.throttled || activeStatus === 'THROTTLED') {
    state = 'THROTTLED'
  } else if (wakeup.suppressionReason === 'DELEGATION_CYCLE_GUARD') {
    state = 'CYCLE_BLOCKED'
  } else if (wakeup.suppressionReason === 'AGENT_PAUSED' || wakeup.suppressionReason === 'AGENT_NOT_ACTIVE') {
    state = 'PAUSED_AGENT'
  } else if (activeStatus === 'COALESCED') {
    state = 'COALESCED'
  } else if (activeStatus === 'PENDING') {
    state = 'PENDING'
  }
  return {
    ...wakeup,
    state,
    eligibleAt,
  }
}

export function isBlockerDependencyError(error: unknown): boolean {
  return error instanceof ApiError && (
    error.data?.code === 'BLOCKED_BY_DEPENDENCIES'
    || (error.status === 422 && Array.isArray(error.data?.blockingTaskKeys))
  )
}

export function blockingKeysForTask(
  task: Pick<TaskSummary, 'blockingTaskKeys' | 'unfinishedBlockerCount' | 'unresolvedBlockerCount'>,
  relations: TaskRelation[] = [],
  taskId?: string,
): string[] {
  const fromRel = taskId
    ? relations
      .filter((r) => r.relationType === 'BLOCKS' && r.targetTaskId === taskId && r.sourceTaskStatus !== 'DONE')
      .map((r) => r.sourceTaskKey)
      .filter(Boolean)
    : []
  const merged = new Set([...(task.blockingTaskKeys ?? []), ...fromRel])
  return Array.from(merged)
}

export function unresolvedBlockerTotal(task: Pick<TaskSummary, 'unfinishedBlockerCount' | 'unresolvedBlockerCount'>): number {
  return task.unresolvedBlockerCount ?? task.unfinishedBlockerCount ?? 0
}

export function isTaskBlockedByDependencies(
  task: Pick<TaskSummary, 'blockingTaskKeys' | 'unfinishedBlockerCount' | 'unresolvedBlockerCount'>,
  relations: TaskRelation[] = [],
  taskId?: string,
): boolean {
  if (blockingKeysForTask(task, relations, taskId).length > 0) return true
  return unresolvedBlockerTotal(task) > 0
}

export function isTaskReadyForWork(task: TaskSummary, relations: TaskRelation[] = []): boolean {
  if (typeof task.readyToWork === 'boolean') return task.readyToWork
  if (typeof task.isReady === 'boolean') return task.isReady
  if (task.status !== 'TODO') return false
  if (task.blockedReason || task.blockedDescriptor) return false
  if ((task.pendingClarificationCount ?? 0) > 0) return false
  return !isTaskBlockedByDependencies(task, relations, task.id)
}

const priorityWeight: Record<TaskPriority, number> = {
  URGENT: 4,
  HIGH: 3,
  MEDIUM: 2,
  LOW: 1,
}

export function sortReadyTasks<T extends Pick<TaskSummary, 'priority' | 'dueAt' | 'createdAt' | 'updatedAt' | 'issueKey'>>(tasks: T[]): T[] {
  return [...tasks].sort((a, b) => {
    const pDiff = (priorityWeight[b.priority] ?? 0) - (priorityWeight[a.priority] ?? 0)
    if (pDiff !== 0) return pDiff
    const dueA = a.dueAt ? Date.parse(a.dueAt) : Number.POSITIVE_INFINITY
    const dueB = b.dueAt ? Date.parse(b.dueAt) : Number.POSITIVE_INFINITY
    if (dueA !== dueB) return dueA - dueB
    const createdA = Date.parse(a.createdAt ?? a.updatedAt)
    const createdB = Date.parse(b.createdAt ?? b.updatedAt)
    if (Number.isFinite(createdA) && Number.isFinite(createdB) && createdA !== createdB) {
      return createdA - createdB
    }
    return a.issueKey.localeCompare(b.issueKey)
  })
}

export function splitTaskRelations(taskId: string, relations: TaskRelation[]): {
  blockedBy: TaskRelation[]
  blocking: TaskRelation[]
  discoveredFrom: TaskRelation[]
  discoveredChildren: TaskRelation[]
  related: TaskRelation[]
} {
  const blockedBy: TaskRelation[] = []
  const blocking: TaskRelation[] = []
  const discoveredFrom: TaskRelation[] = []
  const discoveredChildren: TaskRelation[] = []
  const related: TaskRelation[] = []

  for (const rel of relations) {
    if (rel.relationType === 'BLOCKS') {
      if (rel.targetTaskId === taskId) blockedBy.push(rel)
      else if (rel.sourceTaskId === taskId) blocking.push(rel)
    } else if (rel.relationType === 'DISCOVERED_FROM') {
      if (rel.sourceTaskId === taskId) discoveredFrom.push(rel)
      else if (rel.targetTaskId === taskId) discoveredChildren.push(rel)
    } else {
      related.push(rel)
    }
  }
  return { blockedBy, blocking, discoveredFrom, discoveredChildren, related }
}

export function agentMentionSlug(agent: Pick<Agent, 'name'>): string {
  return agent.name.trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'agent'
}

export function memberMentionSlug(member: Pick<CompanyMember, 'displayName' | 'email'>): string {
  const base = member.displayName?.trim() || member.email.split('@')[0] || 'member'
  return base.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'member'
}

export function clarificationPolicyLabel(policy: ClarificationResolverPolicy): string {
  switch (policy) {
    case 'HUMAN_ONLY': return 'Human decision required'
    case 'NOT_CREATOR': return 'Peer or person can answer'
    case 'ANYONE': return 'Assignee or owner can answer'
  }
}

export function deliveryModeLabel(mode?: ClarificationDeliveryMode | null): string {
  switch (mode) {
    case 'STEERED': return 'Steered into active run'
    case 'COALESCED': return 'Attached to queued run'
    case 'WAKE_FALLBACK': return 'Resumed run'
    default: return 'Resolved'
  }
}

export function blockedReasonLabel(reason?: TaskBlockedReason | null): string {
  switch (reason) {
    case 'NEEDS_CLARIFICATION': return 'Needs clarification'
    case 'WAITING_ON_DEPENDENCY': return 'Waiting on dependency'
    case 'WAITING_ON_APPROVAL': return 'Waiting on approval'
    case 'EXTERNAL': return 'Waiting on external input'
    default: return 'Blocked'
  }
}

export function formatCooldownRemaining(eligibleAt?: string | null, cooldownRemainingSec?: number | null): string {
  let seconds = cooldownRemainingSec ?? null
  if (seconds == null && eligibleAt) {
    const diffMs = new Date(eligibleAt).getTime() - Date.now()
    seconds = Math.max(0, Math.ceil(diffMs / 1000))
  }
  if (seconds == null || seconds <= 0) return 'shortly'
  if (seconds < 60) return `${seconds}s`
  const minutes = Math.ceil(seconds / 60)
  return `${minutes}m`
}

// ── Phase 4: Task Types, Gates, Work Products & Reviews ───────────────────────

export function defaultTaskTypes(companyId: string): TaskType[] {
  return [
    {
      id: 'default-general',
      companyId,
      key: 'GENERAL',
      name: 'General',
      description: 'Flexible default task for fast backlog capture and day-to-day execution.',
      icon: 'layers',
      isDefault: true,
      reviewPolicy: 'NONE',
      fieldSchema: [],
    },
    {
      id: 'default-code-change',
      companyId,
      key: 'CODE_CHANGE',
      name: 'Code Change',
      description: 'Engineering implementation work tracked with branches, commits, and diffs.',
      icon: 'git-branch',
      reviewPolicy: 'NONE',
      fieldSchema: [
        {
          key: 'target_repo_area',
          label: 'Target repo area',
          type: 'TEXT',
          requiredAt: 'READY',
          contractRelevant: true,
        },
        {
          key: 'branch_strategy',
          label: 'Branch strategy',
          type: 'SELECT',
          options: ['WORKTREE_BRANCH', 'PR_REQUIRED'],
          defaultValue: 'WORKTREE_BRANCH',
          requiredAt: 'NEVER',
          contractRelevant: false,
        },
      ],
    },
    {
      id: 'default-research',
      companyId,
      key: 'RESEARCH',
      name: 'Research',
      description: 'Discovery or analysis deliverable with structured output expectations.',
      icon: 'search',
      reviewPolicy: 'NONE',
      fieldSchema: [
        {
          key: 'expected_output_format',
          label: 'Expected output format',
          type: 'SELECT',
          options: ['MARKDOWN_MEMO', 'COMPARISON_TABLE', 'EXECUTIVE_SUMMARY', 'RAW_NOTES'],
          defaultValue: 'MARKDOWN_MEMO',
          requiredAt: 'READY',
          contractRelevant: true,
        },
        {
          key: 'sources_scope',
          label: 'Sources scope',
          type: 'TEXT',
          requiredAt: 'NEVER',
          contractRelevant: false,
        },
      ],
    },
    {
      id: 'default-bug',
      companyId,
      key: 'BUG',
      name: 'Bug',
      description: 'Defect investigation and fix requiring reproduction context before dispatch.',
      icon: 'bug',
      reviewPolicy: 'NONE',
      fieldSchema: [
        {
          key: 'repro_steps',
          label: 'Repro steps',
          type: 'MARKDOWN',
          requiredAt: 'READY',
          contractRelevant: true,
        },
        {
          key: 'severity',
          label: 'Severity',
          type: 'SELECT',
          options: ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'],
          defaultValue: 'MEDIUM',
          requiredAt: 'READY',
          contractRelevant: false,
        },
      ],
    },
    {
      id: 'default-review',
      companyId,
      key: 'REVIEW',
      name: 'Review',
      description: 'Focused verification or sign-off task requiring explicit reviewer approval.',
      icon: 'check-circle',
      reviewPolicy: 'ANY_REVIEWER',
      fieldSchema: [
        {
          key: 'review_scope',
          label: 'Review scope',
          type: 'MARKDOWN',
          requiredAt: 'READY',
          contractRelevant: true,
        },
      ],
    },
  ]
}

export function pruneCustomFieldsForType(
  values: Record<string, unknown>,
  nextType: TaskType | undefined,
  persistedKeys: string[] = [],
): Record<string, unknown> {
  const allowedKeys = new Set((nextType?.fieldSchema ?? []).map((f) => f.key))
  const next: Record<string, unknown> = {}
  for (const [key, val] of Object.entries(values)) {
    if (allowedKeys.has(key) && val !== undefined) {
      next[key] = val
    }
  }
  for (const key of persistedKeys) {
    if (!allowedKeys.has(key)) {
      next[key] = null
    }
  }
  return next
}

export function activityFieldLabel(field: string): string {
  switch (field) {
    case 'status': return 'Status'
    case 'priority': return 'Priority'
    case 'assignee':
    case 'assignedAgentId':
    case 'assigneeUserId': return 'Assignee'
    case 'title': return 'Title'
    case 'description': return 'Description'
    case 'acceptanceCriteria':
    case 'acceptance_criteria': return 'Acceptance criteria'
    case 'dueAt': return 'Schedule'
    case 'linkedDocIds': return 'Linked docs'
    case 'labels': return 'Labels'
    case 'participants': return 'Participants'
    case 'contractVersion': return 'Contract'
    case 'clarification': return 'Clarification'
    case 'taskType':
    case 'taskTypeKey':
    case 'taskTypeId': return 'Task type'
    case 'customFields':
    case 'custom_fields': return 'Custom fields'
    case 'reviewPolicy': return 'Review policy'
    case 'workProduct':
    case 'work_product': return 'Deliverable'
    case 'reviewDecision':
    case 'review_decision': return 'Review decision'
    default: return labelFor(field)
  }
}

export function resolveAvailableTaskTypes(remote: TaskType[] | null | undefined, companyId: string): TaskType[] {
  if (Array.isArray(remote) && remote.length > 0) {
    return remote.filter((t) => !t.archivedAt)
  }
  return defaultTaskTypes(companyId)
}

export function resolveTaskType(
  task: Pick<TaskSummary, 'taskTypeId' | 'taskTypeKey' | 'taskTypeName'> | null | undefined,
  taskTypes: TaskType[],
): TaskType | undefined {
  if (!task) return taskTypes.find((t) => t.isDefault) ?? taskTypes[0]
  if (task.taskTypeId) {
    const byId = taskTypes.find((t) => t.id === task.taskTypeId)
    if (byId) return byId
  }
  if (task.taskTypeKey) {
    const byKey = taskTypes.find((t) => t.key === task.taskTypeKey)
    if (byKey) return byKey
  }
  return undefined
}

export function resolveTaskTypeBadgeName(
  task: Pick<TaskSummary, 'taskTypeId' | 'taskTypeKey' | 'taskTypeName'>,
  taskTypes: TaskType[] = [],
): string | null {
  if (task.taskTypeName) return task.taskTypeName
  const match = resolveTaskType(task, taskTypes)
  if (match) return match.name
  if (task.taskTypeKey && task.taskTypeKey !== 'GENERAL') {
    return task.taskTypeKey.slice(0, 1).toUpperCase() + task.taskTypeKey.slice(1).toLowerCase().replace(/_/g, ' ')
  }
  return null
}

export function isCustomFieldPopulated(value: unknown): boolean {
  if (value === null || value === undefined) return false
  if (typeof value === 'boolean') return true
  if (typeof value === 'number') return Number.isFinite(value)
  if (Array.isArray(value)) return value.length > 0
  return String(value).trim().length > 0
}

export function formatCustomFieldDisplay(field: TaskFieldSchema | undefined, value: unknown): string {
  if (value === null || value === undefined) return ''
  if (typeof value === 'boolean') return value ? 'Yes' : 'No'
  if (Array.isArray(value)) return value.map((item) => String(item)).join(', ')
  if (field?.type === 'SELECT' && typeof value === 'string') {
    if (/^[A-Z0-9_]+$/.test(value)) {
      return value.slice(0, 1).toUpperCase() + value.slice(1).toLowerCase().replace(/_/g, ' ')
    }
  }
  return String(value)
}

export function isMissingRequiredFieldsError(error: unknown): boolean {
  return error instanceof ApiError
    && error.status === 422
    && (error.data?.code === 'MISSING_REQUIRED_FIELDS' || Boolean(error.data?.missingFields?.length))
}

export function extractMissingFields(error: unknown): TaskMissingField[] {
  if (!(error instanceof ApiError)) return []
  return error.data?.missingFields ?? []
}

export function isReviewRequiredError(error: unknown): boolean {
  return error instanceof ApiError
    && error.status === 422
    && (error.data?.code === 'REVIEW_REQUIRED' || Boolean(error.data?.pendingReviewers?.length))
}

export function extractPendingReviewers(error: unknown): TaskPendingReviewer[] {
  if (!(error instanceof ApiError)) return []
  return error.data?.pendingReviewers ?? []
}

export function resolveWorkProductCounts(
  task: Pick<TaskSummary, 'workProductSummary' | 'commitCount' | 'branchCount' | 'prCount' | 'previewCount'>,
  products?: TaskWorkProduct[],
): { commits: number; branches: number; prs: number; previews: number; docs: number } {
  if (Array.isArray(products)) {
    return {
      commits: products.filter((p) => p.productType === 'COMMIT').length,
      branches: products.filter((p) => p.productType === 'BRANCH').length,
      prs: products.filter((p) => p.productType === 'PULL_REQUEST').length,
      previews: products.filter((p) => p.productType === 'PREVIEW_URL' || p.productType === 'RUNTIME_SERVICE').length,
      docs: products.filter((p) => p.productType === 'DOCUMENT' || p.productType === 'ARTIFACT').length,
    }
  }
  const s = task.workProductSummary
  return {
    commits: s?.commitCount ?? task.commitCount ?? 0,
    branches: s?.branchCount ?? task.branchCount ?? 0,
    prs: s?.prCount ?? task.prCount ?? 0,
    previews: s?.previewCount ?? task.previewCount ?? 0,
    docs: (s?.docCount ?? 0) + (s?.artifactCount ?? 0),
  }
}

export function workProductTypeLabel(type: TaskWorkProductType): string {
  switch (type) {
    case 'BRANCH': return 'Branch'
    case 'COMMIT': return 'Commit'
    case 'PULL_REQUEST': return 'Pull request'
    case 'PREVIEW_URL': return 'Live preview'
    case 'DOCUMENT': return 'Document'
    case 'ARTIFACT': return 'Artifact'
    case 'RUNTIME_SERVICE': return 'Runtime service'
  }
}

export function workProductStatusLabel(status: TaskWorkProductStatus): string {
  switch (status) {
    case 'ACTIVE': return 'Active'
    case 'READY_FOR_REVIEW': return 'Ready for review'
    case 'APPROVED': return 'Approved'
    case 'CHANGES_REQUESTED': return 'Changes requested'
    case 'MERGED': return 'Merged'
    case 'CLOSED': return 'Closed'
    case 'DRAFT': return 'Draft'
  }
}

export function workProductStatusTone(status: TaskWorkProductStatus): 'success' | 'warning' | undefined {
  if (status === 'MERGED' || status === 'APPROVED' || status === 'READY_FOR_REVIEW') return 'success'
  if (status === 'CHANGES_REQUESTED' || status === 'DRAFT') return 'warning'
  return undefined
}

export function reviewPolicyLabel(policy?: TaskReviewPolicy | null): string {
  switch (policy) {
    case 'ANY_REVIEWER': return 'Any assigned reviewer'
    case 'ALL_REVIEWERS': return 'All assigned reviewers'
    case 'HUMAN_REQUIRED': return 'Human sign-off required'
    case 'NONE':
    default:
      return 'No mandatory review gate'
  }
}

export type ReviewerVerdictView = {
  key: string
  reviewerType: 'USER' | 'AGENT'
  userId?: string | null
  agentId?: string | null
  name: string
  verdict: 'PENDING' | 'APPROVED' | 'CHANGES_REQUESTED' | 'STALE'
  decision?: TaskReviewDecision
  statusLabel: string
  tone?: 'success' | 'warning'
}

export function buildReviewerVerdictViews(
  task: Pick<TaskDetail, 'contractVersion' | 'participants'>,
  decisions: TaskReviewDecision[],
  participantsOverride?: TaskParticipant[],
): ReviewerVerdictView[] {
  const currentVersion = task.contractVersion ?? 1
  const participants = participantsOverride ?? (Array.isArray(task.participants) ? task.participants : [])
  const assignedReviewers = participants.filter((p) => p.role === 'REVIEWER')

  const latestByActor = new Map<string, TaskReviewDecision>()
  const ordered = [...decisions].sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt))
  for (const d of ordered) {
    const actorId = d.reviewerType === 'USER' ? d.reviewerUserId : d.reviewerAgentId
    const key = `${d.reviewerType}:${actorId ?? d.reviewerLabel ?? d.reviewerName ?? d.id}`
    if (!latestByActor.has(key)) latestByActor.set(key, d)
  }

  const views: ReviewerVerdictView[] = []
  const seenKeys = new Set<string>()

  for (const reviewer of assignedReviewers) {
    const id = reviewer.participantType === 'USER' ? reviewer.userId : reviewer.agentId
    const key = `${reviewer.participantType}:${id ?? reviewer.displayName}`
    seenKeys.add(key)
    const latest = latestByActor.get(key)
    views.push(toReviewerVerdictView(key, reviewer.participantType, reviewer.userId, reviewer.agentId, reviewer.displayName, latest, currentVersion))
  }

  for (const [key, latest] of latestByActor.entries()) {
    if (seenKeys.has(key)) continue
    seenKeys.add(key)
    views.push(toReviewerVerdictView(
      key,
      latest.reviewerType,
      latest.reviewerUserId,
      latest.reviewerAgentId,
      latest.reviewerLabel ?? latest.reviewerName ?? (latest.reviewerType === 'USER' ? 'Person' : 'Agent'),
      latest,
      currentVersion,
    ))
  }

  return views
}

function toReviewerVerdictView(
  key: string,
  reviewerType: 'USER' | 'AGENT',
  userId: string | null | undefined,
  agentId: string | null | undefined,
  name: string,
  latest: TaskReviewDecision | undefined,
  currentVersion: number,
): ReviewerVerdictView {
  if (!latest) {
    return {
      key,
      reviewerType,
      userId,
      agentId,
      name,
      verdict: 'PENDING',
      statusLabel: 'Pending',
    }
  }
  const isStale = latest.stale === true || latest.contractVersion < currentVersion
  if (latest.outcome === 'CHANGES_REQUESTED') {
    return {
      key,
      reviewerType,
      userId,
      agentId,
      name,
      verdict: 'CHANGES_REQUESTED',
      decision: latest,
      statusLabel: isStale ? `Changes requested on v${latest.contractVersion}` : 'Changes requested',
      tone: 'warning',
    }
  }
  if (isStale) {
    return {
      key,
      reviewerType,
      userId,
      agentId,
      name,
      verdict: 'STALE',
      decision: latest,
      statusLabel: `Stale — approved v${latest.contractVersion} (contract updated to v${currentVersion})`,
      tone: 'warning',
    }
  }
  return {
    key,
    reviewerType,
    userId,
    agentId,
    name,
    verdict: 'APPROVED',
    decision: latest,
    statusLabel: `Approved v${latest.contractVersion}`,
    tone: 'success',
  }
}
