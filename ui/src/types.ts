export type ProjectType = 'SOFTWARE' | 'BUSINESS' | 'CREATIVE_PROJECT' | 'RESEARCH' | 'OTHER'

export type WorkStyle = 'STEP_BY_STEP' | 'PLAN_AHEAD' | 'FLEXIBLE'

export type Profile = {
  id: string
  email: string
  displayName: string | null
  projectType: ProjectType | null
  workStyle: WorkStyle | null
  onboardingCompleted: boolean
  activity: unknown
}

export type Company = {
  id: string
  name: string
  goal: string | null
  createdAt: string
}

export type WorkspaceSection = 'overview' | 'tasks' | 'agents' | 'docs' | 'settings'

export type AppRoute =
  | { kind: 'root' }
  | { kind: 'new-company' }
  | { kind: 'company'; companyId: string; section: WorkspaceSection }
  | { kind: 'unknown' }
