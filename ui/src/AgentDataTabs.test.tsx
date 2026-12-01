import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { AgentSecretsTab } from './AgentDataTabs'

it('replaces a secret by alias without filling or displaying the previous value', async () => {
  const user = userEvent.setup()
  const path = '/api/companies/company/agents/agent/secrets'
  const summary = { id: 'binding', alias: 'SERVICE_KEY', maskedLast4: 'old1' }
  const request = vi.mocked(fetch).mockImplementation(async (_url, init) =>
    Response.json(init?.method === 'PUT' ? summary : [summary]))
  render(<AgentSecretsTab token="fixture" companyId="company" agentId="agent" />)
  await user.click(await screen.findByRole('button', { name: 'Replace value' }))
  const dialog = within(screen.getByRole('dialog'))
  expect(dialog.getByLabelText('Alias')).toHaveValue('SERVICE_KEY')
  expect(dialog.getByLabelText('Secret value')).toHaveValue('')
  await user.type(dialog.getByLabelText('Secret value'), 'replacement-value')
  await user.click(dialog.getByRole('button', { name: 'Save secret binding' }))
  expect(await screen.findByText('SERVICE_KEY')).toBeVisible()
  expect(request).toHaveBeenCalledWith(path, expect.objectContaining({
    method: 'PUT', body: JSON.stringify({ alias: 'SERVICE_KEY', value: 'replacement-value' }),
  }))
  expect(screen.queryByDisplayValue('replacement-value')).toBeNull()
})
