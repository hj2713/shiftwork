import { makeAssistantDataUI } from '@assistant-ui/react'
import type { CSSProperties } from 'react'
import type { ChatContentPart } from './types'

type Row = Record<string, string | number | boolean | null>
type Column = { key: string; label: string; align?: 'left' | 'center' | 'right' }
type Series = { key: string; label: string }
const record = (value: unknown): value is Record<string, unknown> => !!value && typeof value === 'object' && !Array.isArray(value)
const string = (value: unknown): value is string => typeof value === 'string'
const finite = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value)
const leafTypes = new Set(['text', 'table', 'chart', 'metric_cards', 'image', 'video'])
const colors = ['var(--accent)', 'var(--success)', 'var(--warning)', 'var(--ink-secondary)', '#55749b', '#ac6b75']

export function isSupportedChatPart(value: unknown, child = false): value is ChatContentPart {
  if (!record(value) || !string(value.id) || value.version !== 1 || !string(value.type) || !record(value.data)) return false
  const data = value.data
  if (value.type === 'text') return string(data.text) && ['markdown', 'plain'].includes(String(data.format))
  if (value.type === 'table') return Array.isArray(data.columns) && data.columns.length <= 25
    && data.columns.every((col) => record(col) && string(col.key) && string(col.label))
    && Array.isArray(data.rows) && data.rows.length <= 200 && data.rows.every(record)
  if (value.type === 'chart') return ['line', 'bar', 'area', 'pie', 'scatter'].includes(String(data.chartKind))
    && string(data.xKey) && Array.isArray(data.series) && data.series.length <= 12
    && data.series.every((series) => record(series) && string(series.key) && string(series.label))
    && Array.isArray(data.points) && data.points.length <= 200 && data.points.every(record)
  if (value.type === 'metric_cards') return Array.isArray(data.cards) && data.cards.length <= 12
    && data.cards.every((card) => record(card) && string(card.label) && (string(card.value) || finite(card.value)))
  if (value.type === 'image' || value.type === 'video') return string(data.mediaId) && string(data.url) && string(data.mimeType)
  if (value.type === 'dashboard' && !child) return Array.isArray(data.children) && data.children.length <= 12
    && data.children.every((part) => record(part) && leafTypes.has(String(part.type)) && isSupportedChatPart(part, true))
  return false
}

const scalar = (value: unknown) => value === null || value === undefined ? '—' : String(value)

function DataTable({ columns, rows }: { columns: Column[]; rows: Row[] }) {
  return <div className="chat-visual-table-scroll"><table><thead><tr>
    {columns.map((column) => <th key={column.key} scope="col" style={{ textAlign: column.align ?? 'left' }}>{column.label}</th>)}
  </tr></thead><tbody>{rows.map((row, index) => <tr key={index}>
    {columns.map((column) => <td key={column.key} style={{ textAlign: column.align ?? 'left' }}>{scalar(row[column.key])}</td>)}
  </tr>)}</tbody></table></div>
}

function Chart({ title, data }: { title: string; data: Record<string, unknown> }) {
  const kind = data.chartKind as string
  const xKey = data.xKey as string
  const series = data.series as Series[]
  const points = data.points as Row[]
  const values = points.flatMap((point) => series.map((item) => point[item.key]).filter(finite))
  if (!values.length) return <p className="work-meta">No chart values available.</p>
  const low = Math.min(0, ...values); const high = Math.max(0, ...values); const span = high - low || 1
  const y = (value: number) => 120 - (value - low) / span * 100
  const x = (index: number) => 20 + index / Math.max(1, points.length - 1) * 280
  const labels = points.map((point) => scalar(point[xKey]))
  const summary = `${title}: ${series.map((item) => `${item.label} ${points.slice(0, 8).map((point) => scalar(point[item.key])).join(', ')}${points.length > 8 ? ', and more' : ''}`).join('; ')}`
  const pieValues = points.map((point) => Math.max(0, Number(point[series[0]?.key]) || 0))
  const pieTotal = pieValues.reduce((sum, value) => sum + value, 0)
  if (kind === 'pie' && pieTotal === 0) return <p className="work-meta">No positive chart values available.</p>
  let pieAngle = -Math.PI / 2
  return <div className="chat-visual-chart">
    <svg role="img" aria-label={summary} viewBox="0 0 320 140" preserveAspectRatio="none">
      {kind === 'pie' && pieTotal > 0 && pieValues.filter((value) => value > 0).length === 1
        ? <circle cx="160" cy="70" r="50" fill={colors[pieValues.findIndex((value) => value > 0) % colors.length]} />
        : kind === 'pie' && pieTotal > 0 ? pieValues.map((value, index) => {
        const start = pieAngle; const sweep = value / pieTotal * Math.PI * 2; pieAngle += sweep
        if (!value) return null
        const sx = 160 + Math.cos(start) * 50; const sy = 70 + Math.sin(start) * 50
        const ex = 160 + Math.cos(pieAngle) * 50; const ey = 70 + Math.sin(pieAngle) * 50
        return <path key={index} d={`M160 70 L${sx} ${sy} A50 50 0 ${sweep > Math.PI ? 1 : 0} 1 ${ex} ${ey} Z`}
          fill={colors[index % colors.length]}><title>{labels[index]}: {value}</title></path>
      }) : series.map((item, seriesIndex) => {
        const color = colors[seriesIndex % colors.length]
        const seriesPoints = points.map((point, index) => ({ index, value: point[item.key] }))
          .filter((point): point is { index: number; value: number } => finite(point.value))
        if (kind === 'bar') return seriesPoints.map(({ index, value }) => {
          const width = Math.min(30, 220 / Math.max(1, points.length * series.length))
          const center = x(index) + (seriesIndex - (series.length - 1) / 2) * width
          return <rect key={`${item.key}-${index}`} x={center - width * .42} y={Math.min(y(value), y(0))} width={width * .84}
            height={Math.max(1, Math.abs(y(value) - y(0)))} fill={color}><title>{labels[index]} · {item.label}: {value}</title></rect>
        })
        if (kind === 'scatter') return seriesPoints.map(({ index, value }) => <circle key={`${item.key}-${index}`} cx={x(index)} cy={y(value)} r="3" fill={color}>
          <title>{labels[index]} · {item.label}: {value}</title></circle>)
        const segments: { index: number; value: number }[][] = []
        let segment: { index: number; value: number }[] = []
        points.forEach((point, index) => {
          const value = point[item.key]
          if (finite(value)) segment.push({ index, value })
          else if (segment.length) { segments.push(segment); segment = [] }
        })
        if (segment.length) segments.push(segment)
        return <g key={item.key}>
          {segments.map((group, groupIndex) => {
            const coordinates = group.map(({ index, value }) => `${x(index)},${y(value)}`).join(' ')
            return <g key={groupIndex}>
              {kind === 'area' && group.length > 1 && <polygon points={`${x(group[0].index)},${y(0)} ${coordinates} ${x(group.at(-1)!.index)},${y(0)}`} fill={color} opacity=".18" />}
              <polyline points={coordinates} fill="none" stroke={color} strokeWidth="2" vectorEffect="non-scaling-stroke" />
            </g>
          })}
          {seriesPoints.map(({ index, value }) => <circle key={index} cx={x(index)} cy={y(value)} r="2.5" fill={color}>
            <title>{labels[index]} · {item.label}: {value}</title></circle>)}
        </g>
      })}
    </svg>
    <div className="chat-visual-chart-labels" aria-hidden="true">{labels.length <= 12 && labels.map((label, index) => <span key={index}>{label}</span>)}</div>
    <div className="chat-visual-legend">{series.map((item, index) => <span key={item.key}><i style={{ background: colors[index % colors.length] }} />{item.label}</span>)}</div>
    <details><summary>View chart data</summary><DataTable columns={[{ key: xKey, label: xKey }, ...series.map((item) => ({ key: item.key, label: item.label }))]} rows={points} /></details>
  </div>
}

export function ChatVisualContent({ part }: { part: ChatContentPart }) {
  if (!isSupportedChatPart(part)) return null
  if (part.type === 'text') return <p className="chat-plain-text">{String(part.data.text)}</p>
  if (part.type === 'dashboard') {
    const children = part.data.children as ChatContentPart[]
    const columns = Math.max(1, Math.min(4, Number(part.data.columns) || 2))
    return <section className="chat-visual-dashboard" aria-label={part.title || 'Dashboard'}>
      {part.title && <h3>{part.title}</h3>}
      <div style={{ '--dashboard-columns': columns } as CSSProperties}>{children.map((child) => <ChatVisualContent key={child.id} part={child} />)}</div>
      <Provenance part={part} />
    </section>
  }
  return <section className="chat-visual-widget">
    {part.title && <h4>{part.title}</h4>}
    {part.type === 'table' && <DataTable columns={part.data.columns as Column[]} rows={part.data.rows as Row[]} />}
    {part.type === 'chart' && <Chart title={part.title || 'Chart'} data={part.data} />}
    {part.type === 'metric_cards' && <div className="chat-visual-metrics">{(part.data.cards as Row[]).map((card, index) =>
      <div key={index}><span>{scalar(card.label)}</span><strong>{scalar(card.formattedValue ?? card.value)}</strong>
        {card.delta != null && <small data-trend={scalar(card.trend)}>{scalar(card.delta)}</small>}</div>)}</div>}
    {(part.type === 'image' || part.type === 'video') && <p className="work-meta">{part.type === 'image' ? 'Image' : 'Video'} preview available when media storage is enabled.
      {string(part.data.caption) && <> {part.data.caption}</>}</p>}
    <Provenance part={part} />
  </section>
}

function Provenance({ part }: { part: ChatContentPart }) {
  const source = part.provenance
  if (!source) return null
  return <span className="chat-visual-source">{source.verified ? 'Verified tool result' : 'Agent output'}
    {source.label ? ` · ${source.label}` : ''}</span>
}

export const ChatVisualDataUI = makeAssistantDataUI<ChatContentPart>({
  name: 'shiftwork-content',
  render: ({ data }) => <ChatVisualContent part={data} />,
})
