import type { Agent, Company } from '../types'

export const fixtureDate = '2026-11-28T00:00:00Z'

export function makeCompany(changes: Partial<Company> = {}): Company {
  return { id: 'company', name: 'Field Notes', goal: null, createdAt: fixtureDate, ...changes }
}

export function makeAgent(changes: Partial<Agent> = {}): Agent {
  return {
    id: 'agent', companyId: 'company', name: 'Scout', jobTitle: 'Researcher', roleType: 'RESEARCHER',
    description: null, status: 'ACTIVE', isLead: false, characterVersion: 'cap-v1', paletteId: 'forest',
    responsibleUserId: 'owner', responsibleUserLabel: 'Taylor', reportsToAgentId: null, reportsToAgentName: null,
    provider: 'OPENAI', preferredAuthKind: null, connectionOverrideId: null, useResponsibleUserDefault: true,
    runnerId: null, modelId: null, thinkingEffort: 'AUTO', timeoutSec: 300, graceSec: 15, enabledCapabilities: [],
    permissions: {
      canPublishDocs: false, canEditDocs: false, canCreateTasks: false, canAssignTasksWithinCompany: false,
      canWebSearch: false, requireApprovalForExternalSend: true, requireApprovalForDocPublish: true, allowedEgressDomains: [],
    },
    heartbeat: {
      enabled: false, intervalSec: 300, cooldownSec: 10, wakeOnDemand: true, maxConcurrentRuns: 1,
      skipWhenNoActionableWork: true, timezone: null, shiftStartLocal: null, shiftEndLocal: null,
    },
    createdAt: fixtureDate, updatedAt: fixtureDate, ...changes,
  }
}
