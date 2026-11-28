import { ApiError } from './api'

export const COMPANY_NAME_MAX = 120
export const COMPANY_GOAL_MAX = 4000

export function companyMonogram(name: string): string {
  const words = name
    .trim()
    .split(/\s+/)
    .map((word) => word.replace(/[^a-zA-Z0-9]/g, ''))
    .filter(Boolean)

  if (words.length >= 2) {
    return `${words[0][0]}${words[1][0]}`.toUpperCase()
  }
  if (words.length === 1) {
    return words[0].slice(0, 2).toUpperCase()
  }
  return 'SW'
}

export type CompanyValidationResult =
  | { valid: true; name: string; goal: string | null }
  | { valid: false; nameError?: string; goalError?: string }

export function validateCompanyInput(rawName: string, rawGoal: string): CompanyValidationResult {
  const name = rawName.trim()
  const goalTrimmed = rawGoal.trim()

  let nameError: string | undefined
  let goalError: string | undefined

  if (!name) {
    nameError = 'Enter a company name.'
  } else if (name.length > COMPANY_NAME_MAX) {
    nameError = `Company name must be ${COMPANY_NAME_MAX} characters or fewer.`
  } else if (name.includes('\u0000')) {
    nameError = 'Company name contains an unsupported character.'
  }

  if (goalTrimmed.length > COMPANY_GOAL_MAX) {
    goalError = `Project goal must be ${COMPANY_GOAL_MAX.toLocaleString()} characters or fewer.`
  } else if (rawGoal.includes('\u0000')) {
    goalError = 'Project goal contains an unsupported character.'
  }

  if (nameError || goalError) {
    return { valid: false, nameError, goalError }
  }

  return {
    valid: true,
    name,
    goal: goalTrimmed.length > 0 ? goalTrimmed : null,
  }
}

export function formatCompanySaveError(error: unknown, mode: 'create' | 'update'): string {
  if (error instanceof ApiError) {
    if (mode === 'update' && (error.status === 405 || error.status === 501)) {
      return `Saving company updates is not available on this server yet (HTTP ${error.status}). Your edits remain in the form.`
    }
    if (mode === 'update' && error.status === 404) {
      return 'This company could not be found or you no longer have access to it (HTTP 404).'
    }
    if (error.status === 400) {
      return error.details
        ? `Check the company name and goal: ${error.details}`
        : 'Check the company name and goal and try again (HTTP 400).'
    }
    if (error.status === 401 || error.status === 403) {
      return `Your session expired or lacks permission (HTTP ${error.status}). Sign in again and retry.`
    }
    return error.message
  }

  return mode === 'create'
    ? 'Could not reach Shiftwork while creating your company. Check your connection and try again.'
    : 'Could not reach Shiftwork while saving your company settings. Check your connection and try again.'
}

export function formatCreatedDate(isoTimestamp: string): string {
  const parsed = new Date(isoTimestamp)
  if (Number.isNaN(parsed.getTime())) return ''
  return new Intl.DateTimeFormat('en-US', {
    month: 'short',
    day: 'numeric',
    year: 'numeric',
  }).format(parsed)
}
