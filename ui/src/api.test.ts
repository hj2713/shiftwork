import { expect, it, vi } from 'vitest'
import { deleteRunner, fetchAgent, startTaskRun } from './api'

it('encodes the resource path and forwards the bearer token and abort signal', async () => {
  const controller = new AbortController()
  const request = vi.mocked(fetch).mockResolvedValue(Response.json({ id: 'agent/name' }))
  await expect(fetchAgent('test-token', 'c/name', 'agent/name', controller.signal)).resolves.toEqual({ id: 'agent/name' })
  expect(request).toHaveBeenCalledWith('/api/companies/c%2Fname/agents/agent%2Fname', expect.objectContaining({
    cache: 'no-store', headers: { Authorization: 'Bearer test-token' }, signal: controller.signal,
  }))
})

it('preserves conflict details from the backend error envelope', async () => {
  vi.mocked(fetch).mockResolvedValue(new Response(JSON.stringify({
    detail: 'Task has an active run.',
    code: 'TASK_ALREADY_RUNNING',
    details: { activeRunId: 'active-run' },
  }), { status: 409, headers: { 'Content-Type': 'application/problem+json' } }))
  await expect(startTaskRun('test-token', 'company', 'task')).rejects.toMatchObject({
    name: 'ApiError', status: 409, details: 'Task has an active run.',
    data: { code: 'TASK_ALREADY_RUNNING', activeRunId: 'active-run' },
  })
})

it('handles responses with no JSON body', async () => {
  const response = new Response(null, { status: 204 })
  const parse = vi.spyOn(response, 'json')
  vi.mocked(fetch).mockResolvedValue(response)
  await expect(deleteRunner('test-token', 'runner')).resolves.toBeUndefined()
  expect(parse).not.toHaveBeenCalled()
})
