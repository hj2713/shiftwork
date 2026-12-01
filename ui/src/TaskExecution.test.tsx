import { render, screen, fireEvent, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { NewTaskDialog, RunDetailDialog, TaskWorkspace } from './TaskWorkspace'
import type { Agent, TaskDetail, TaskRun } from './types'

const company = { id: 'company', name: 'Field Notes', goal: null, createdAt: '2026-11-28T00:00:00Z' }
const manualRun: TaskRun = {
  id: 'run', shortId: 'run-short', companyId: company.id, taskId: 'task', taskIssueKey: 'SW-1',
  agentId: 'agent', agentName: 'Scout', trigger: 'ON_DEMAND', status: 'AWAITING_MANUAL',
  cancelRequested: false, failureKind: null, failureMessage: null, connectionLabel: null, credentialOwnerLabel: null, runnerName: null,
  durationMs: null, usage: null, outputText: null, startedAt: null, finishedAt: null, createdAt: company.createdAt,
  manualHandoffPacket: {
    runId: 'run', taskId: 'task', issueKey: 'SW-1', agentName: 'Scout', packetMarkdown: '# Research',
    contextDocTitles: [], acceptanceChecklist: [], createdAt: company.createdAt,
  },
}
const task = {
  id: 'task', companyId: company.id, issueKey: 'SW-1', title: 'Research', status: 'TODO',
  priority: 'MEDIUM', assignedAgentId: 'agent', assignedAgentName: 'Scout', activeRunId: null,
  activeRunStatus: null, linkedDocIds: [],
}

it.each([null, undefined])('omits the source-message action on tasks with sourceChat %s', async (sourceChat) => {
  vi.mocked(fetch).mockImplementation(async (input) => Response.json(String(input).endsWith('/tasks/task')
    ? { ...task, sourceChat, assignedAgentId: null } : {}))
  render(<TaskWorkspace token="fixture" company={company} taskId="task" />)
  expect(await screen.findByRole('heading', { name: task.title })).toBeVisible()
  expect(screen.queryByRole('link', { name: 'Open source message' })).toBeNull()
})

it('blocks concurrent starts and opens the run returned by conflict recovery', async () => {
  let finish!: (value: Response) => void
  const start = vi.fn(() => new Promise<Response>((resolve) => { finish = resolve }))
  let conflict = false
  vi.mocked(fetch).mockImplementation(async (input, options) => {
    const path = String(input)
    if (path.endsWith('/tasks/task/runs') && options?.method === 'POST') return start()
    if (path.endsWith('/tasks/task')) return Response.json(conflict
      ? { ...task, activeRunId: 'run', activeRunStatus: 'AWAITING_MANUAL' } : task)
    if (path.endsWith('/agents/agent')) return Response.json({ id: 'agent', status: 'ACTIVE' })
    if (path.endsWith('/runs/run')) return Response.json(manualRun)
    throw new Error('Unhandled fixture URL')
  })
  render(<TaskWorkspace token="fixture" company={company} taskId="task" />)
  const button = await screen.findByRole('button', { name: 'Start run' })
  await waitFor(() => expect(button).toBeEnabled())
  fireEvent.click(button)
  fireEvent.click(button)
  expect(start).toHaveBeenCalledTimes(1)
  conflict = true
  finish(Response.json({ code: 'TASK_ALREADY_RUNNING', message: 'An active run exists.' }, { status: 409 }))
  expect(await screen.findByRole('dialog', { name: 'Manual handoff' })).toBeVisible()
  expect(screen.getByText('A run is already active for this task.')).toBeInTheDocument()
})

it('falls back to selection when clipboard access fails and rejects an empty result', async () => {
  const user = userEvent.setup()
  vi.spyOn(navigator.clipboard, 'writeText').mockRejectedValue(new Error('Unavailable'))
  const request = vi.mocked(fetch).mockImplementation(async () => Response.json(manualRun))
  render(<RunDetailDialog token="fixture" companyId={company.id} runId="run" onClose={() => {}} />)
  await user.click(await screen.findByRole('button', { name: 'Copy Shiftwork Packet' }))
  expect(screen.getByLabelText('Shiftwork Packet')).toHaveFocus()
  expect(screen.getByText('Press Cmd/Ctrl+C to copy the selected packet.')).toBeVisible()
  await user.type(screen.getByLabelText('Result'), '  ')
  await user.click(screen.getByRole('button', { name: 'Submit manual result' }))
  expect(screen.getByRole('alert')).toHaveTextContent('Enter a result before submitting.')
  expect(request).toHaveBeenCalledTimes(1)
})

it('sends a local schedule as an instant and saves selected company document IDs', async () => {
  const user = userEvent.setup()
  const requests: unknown[] = []
  vi.mocked(fetch).mockImplementation(async (input, options) => {
    if (String(input).endsWith('/docs')) return Response.json([{ id: 'doc', title: 'Release notes' }])
    if (String(input).endsWith('/tasks')) {
      requests.push(JSON.parse(String(options?.body)))
      return Response.json(task, { status: 201 })
    }
    throw new Error('Unhandled fixture URL')
  })
  render(<NewTaskDialog token="fixture" companyId={company.id} agents={[{ id: 'agent', name: 'Scout', status: 'ACTIVE' } as Agent]}
    onClose={() => {}} onSaved={() => {}} />)
  await user.type(screen.getByLabelText('Title'), 'Scheduled task')
  await user.selectOptions(screen.getByLabelText('Assigned agent'), 'agent')
  fireEvent.change(screen.getByLabelText('Schedule for'), { target: { value: '2030-06-01T09:00' } })
  await user.click(await screen.findByRole('checkbox', { name: 'Release notes' }))
  await user.click(screen.getByRole('button', { name: 'Create task' }))
  await waitFor(() => expect(requests).toEqual([expect.objectContaining({
    dueAt: new Date('2030-06-01T09:00').toISOString(), linkedDocIds: ['doc'],
  })]))
})

it('keeps the stored schedule and links when an unrelated edit is saved', async () => {
  const user = userEvent.setup()
  const requests: Record<string, unknown>[] = []
  vi.mocked(fetch).mockImplementation(async (input, options) => {
    if (String(input).endsWith('/docs')) return Response.json([{ id: 'doc', title: 'Release notes' }])
    if (String(input).endsWith('/tasks/task')) {
      requests.push(JSON.parse(String(options?.body)))
      return Response.json(task)
    }
    throw new Error('Unhandled fixture URL')
  })
  render(<NewTaskDialog token="fixture" companyId={company.id} agents={[{ id: 'agent', name: 'Scout', status: 'ACTIVE' } as Agent]}
    task={{ ...task, linkedDocIds: ['doc'], dueAt: '2030-06-01T09:00:30Z' } as TaskDetail}
    onClose={() => {}} onSaved={() => {}} />)
  expect(await screen.findByRole('checkbox', { name: 'Release notes' })).toBeChecked()
  await user.click(screen.getByRole('button', { name: 'Save task' }))
  await waitFor(() => expect(requests).toHaveLength(1))
  expect(requests[0]).not.toHaveProperty('dueAt')
  expect(requests[0]).not.toHaveProperty('linkedDocIds')
})
