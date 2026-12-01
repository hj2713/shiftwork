import { useId } from 'react'
import type { ApprovalRequest } from './types'

function record(value: unknown): Record<string, unknown> {
  return typeof value === 'object' && value !== null ? value as Record<string, unknown> : {}
}

function readable(value: unknown) {
  return typeof value === 'string' ? value.trim() : ''
}

function displayText(value: string) {
  return value
    .replace(/(?:\b(?:bearer|x-api-key\s*:)[ \t]+)[^\s"',;]+|\b(?:sk-|swr_|swp_|oaiapp_|AIza)[A-Za-z0-9_-]{16,}/gi, '[redacted]')
    .replace(/\b[\w-]*(?:TOKEN|API_KEY|SECRET|PASSWORD)\s*=\s*(?:"[^"]*"|'[^']*'|[^\s;]+)/gi, '[redacted]')
    .replace(/(?:^|(?<=[\s"'=]))(?:\/(?:[^/\s"']+\/)+[^\s"']+|[A-Z]:[\\/][^\s"']+)/gi, '[local path]')
    .slice(0, 4_000)
}

export function permissionDetails(item: ApprovalRequest) {
  let payload = item.payloadDiffJson
  if (typeof payload === 'string') {
    try { payload = JSON.parse(payload) } catch { return null }
  }
  const details = record(payload)
  const tool = record(details.toolCall)
  const input = record(tool.rawInput ?? details.rawInput)
  const options = (Array.isArray(details.options) ? details.options : []).flatMap((value) => {
    const option = record(value)
    const id = readable(option.optionId)
    const name = readable(option.name)
    const kind = readable(option.kind)
    if (!id || id.length > 120 || !name || !['allow_once', 'allow_always', 'reject_once', 'reject_always'].includes(kind)) return []
    return [{ id, name: displayText(name), kind }]
  })
  const path = readable(details.path) || readable(input.path) || readable(input.file_path)
    || readable(record(Array.isArray(tool.locations) ? tool.locations[0] : null).path)
  return {
    title: displayText(readable(tool.title)),
    command: displayText(readable(details.command) || readable(input.command) || readable(input.cmd)),
    path: path && !/^(?:[A-Za-z]:|[\\/]|file:)/i.test(path) ? path : '',
    consequences: displayText(readable(details.consequences)),
    options,
  }
}

export function PermissionApprovalFields({ item, decision, selected, onSelect }: {
  item: ApprovalRequest; decision: 'APPROVED' | 'REJECTED' | undefined
  selected: string; onSelect: (choice: string) => void
}) {
  const id = useId()
  const details = permissionDetails(item)
  if (!details) return null
  const choices = decision && details.options.filter((option) => option.kind.startsWith(decision === 'APPROVED' ? 'allow_' : 'reject_'))
  return <div className="work-stack">
    {details.title && details.title !== item.summary && <p className="work-prose">{details.title}</p>}
    {details.command && <div><p className="work-meta">Command</p><pre className="work-prose run-output">{details.command}</pre></div>}
    {details.path && <div><p className="work-meta">Workspace path</p><code>{details.path}</code></div>}
    {details.consequences && <p className="work-prose">{details.consequences}</p>}
    {choices && choices.length > 0 && <div className="work-form">
      <label htmlFor={id}>Permission option</label>
      <select id={id} value={selected} onChange={(event) => onSelect(event.target.value)}>
        <option value="">Choose an option</option>
        {choices.map((option) => <option value={option.id} key={option.id}>{option.name}</option>)}
      </select>
    </div>}
  </div>
}

export function needsPermissionOption(item: ApprovalRequest, decision: 'APPROVED' | 'REJECTED') {
  return permissionDetails(item)?.options.some((option) => option.kind.startsWith(decision === 'APPROVED' ? 'allow_' : 'reject_')) ?? false
}
