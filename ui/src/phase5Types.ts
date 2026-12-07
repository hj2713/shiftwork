export type MemoryTier = 'CORE' | 'EPISODIC' | 'ARCHIVAL'

export type MemoryInput = {
  agentId: string | null
  taskId: string | null
  tier: MemoryTier
  scope: 'COMPANY' | 'AGENT' | 'TASK'
  memoryKey: string
  title: string
  content: string
  tags: string[]
  importance: number
  confidence: number
  pinned: boolean
  sourceRunId: string | null
  sourceCommitSha: string | null
}

export type MemoryRecord = MemoryInput & { id: string; updatedAt: string; byteSize: number; archivedAt: string | null; supersededById: string | null }

export type SkillInput = {
  agentId: string | null
  slug: string
  title: string
  summary: string | null
  skillMarkdown: string
  triggerKeywords: string[]
  confidence: number
  verifiedRunId: string | null
  status: 'CANDIDATE' | 'ACTIVE' | 'ARCHIVED'
}

export type LearnedSkill = SkillInput & { id: string; updatedAt: string; usageCount: number }

export type DreamingRun = {
  id: string
  triggerKind: 'SCHEDULED' | 'MANUAL' | 'IDLE'
  memoriesScanned: number
  duplicatesMerged: number
  memoriesArchived: number
  skillsProposed: number
  docProposals: string[]
  summary: string
  createdAt: string
}

export type WatchdogIntervention = {
  id: string
  companyId: string
  runId: string
  triggerKind: 'NO_PROGRESS_LOOP' | 'BUDGET_BURN' | 'GOAL_DRIFT'
  actionTaken: 'STEER_HINT' | 'ESCALATE_PAUSE' | 'HALT_SNAPSHOT'
  checkpointId: string | null
  createdAt: string
}

export type RunCheckpoint = {
  id: string
  companyId: string
  runId: string
  turnNumber: number
  engineId: string | null
  createdAt: string
}

export type GitHubPreferences = {
  repoFullName: string
  defaultBaseBranch: string
  openPrOnApprove: boolean
  autoPushRunBranches: boolean
}

export type GitHubIntegration = { connected: false } | { connected: true; installation: GitHubPreferences }

export type RunMemoryCitation = {
  runId: string
  itemKind: 'MEMORY' | 'SKILL'
  itemId: string
  title: string | null
  keyOrSlug: string | null
  tier: MemoryTier | null
  injectedAt: string
}
