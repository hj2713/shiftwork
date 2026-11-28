import type { Company, Profile, ProjectType, WorkStyle } from './types'

export class ApiError extends Error {
  readonly status: number
  readonly details?: string

  constructor(status: number, message: string, details?: string) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.details = details
  }
}

async function readErrorDetails(response: Response): Promise<string | undefined> {
  try {
    const contentType = response.headers.get('content-type') ?? ''
    if (!contentType.includes('application/json')) return undefined
    const body = await response.json() as { message?: unknown; detail?: unknown; error?: unknown }
    if (typeof body.detail === 'string' && body.detail.trim()) return body.detail.trim()
    if (typeof body.message === 'string' && body.message.trim()) return body.message.trim()
    if (typeof body.error === 'string' && body.error.trim()) return body.error.trim()
  } catch {
    // Ignore unparseable error payloads and fall back to status-based messaging.
  }
  return undefined
}

async function requestJson<T>(
  path: string,
  accessToken: string,
  init: RequestInit & { fallbackError: string },
): Promise<T> {
  const { fallbackError, headers, ...rest } = init
  const response = await fetch(path, {
    cache: 'no-store',
    ...rest,
    headers: {
      Authorization: `Bearer ${accessToken}`,
      ...headers,
    },
  })

  if (!response.ok) {
    const details = await readErrorDetails(response)
    throw new ApiError(response.status, `${fallbackError} (HTTP ${response.status}).`, details)
  }

  return response.json() as Promise<T>
}

export function fetchProfile(accessToken: string, signal?: AbortSignal): Promise<Profile> {
  return requestJson<Profile>('/api/me', accessToken, {
    signal,
    fallbackError: 'Could not load your Shiftwork profile',
  })
}

export function saveOnboardingProfile(
  accessToken: string,
  input: { displayName: string; projectType: ProjectType; workStyle: WorkStyle },
): Promise<Profile> {
  return requestJson<Profile>('/api/me/profile', accessToken, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
    fallbackError: 'Could not save your profile',
  })
}

export function fetchCompanies(accessToken: string, signal?: AbortSignal): Promise<Company[]> {
  return requestJson<Company[]>('/api/companies', accessToken, {
    signal,
    fallbackError: 'Could not load your companies',
  })
}

export function fetchCompany(accessToken: string, companyId: string, signal?: AbortSignal): Promise<Company> {
  return requestJson<Company>(`/api/companies/${encodeURIComponent(companyId)}`, accessToken, {
    signal,
    fallbackError: 'Could not load this company',
  })
}

export function createCompany(
  accessToken: string,
  input: { name: string; goal: string | null },
): Promise<Company> {
  return requestJson<Company>('/api/companies', accessToken, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
    fallbackError: 'Could not create company',
  })
}

export function updateCompany(
  accessToken: string,
  companyId: string,
  input: { name: string; goal: string | null },
): Promise<Company> {
  return requestJson<Company>(`/api/companies/${encodeURIComponent(companyId)}`, accessToken, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
    fallbackError: 'Could not save company settings',
  })
}
