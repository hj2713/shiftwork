import { useState, type ComponentProps } from 'react'
import { MarkdownTextPrimitive, type CodeHeaderProps } from '@assistant-ui/react-markdown'
import remarkGfm from 'remark-gfm'

export const chatMarkdownPlugins = [remarkGfm]

function sanitizeMarkdownHref(href?: string): string | null {
  if (!href) return null
  const trimmed = href.trim()
  if (!trimmed) return null
  if (/^(https?:|mailto:)/i.test(trimmed) || /^\/(?![/\\])/.test(trimmed) || trimmed.startsWith('#')) {
    return trimmed
  }
  return null
}

export function ChatMarkdownLink({ href, children }: ComponentProps<'a'>) {
  const safeHref = sanitizeMarkdownHref(href)
  if (!safeHref) return <span>{children}</span>
  const isExternal = /^(https?:|mailto:)/i.test(safeHref)
  return (
    <a
      href={safeHref}
      target={isExternal ? '_blank' : undefined}
      rel={isExternal ? 'noopener noreferrer' : undefined}
    >
      {children}
    </a>
  )
}

function CodeHeader({ language, code }: CodeHeaderProps) {
  const [copied, setCopied] = useState(false)

  async function copyCode() {
    await navigator.clipboard.writeText(code.trimEnd())
    setCopied(true)
    window.setTimeout(() => setCopied(false), 2000)
  }

  return <div className="chat-code-header">
    <span>{language || 'Code'}</span>
    <button type="button" onClick={() => void copyCode()}>{copied ? 'Copied' : 'Copy code'}</button>
  </div>
}

export function ChatMarkdown() {
  return <MarkdownTextPrimitive className="chat-markdown" remarkPlugins={chatMarkdownPlugins} defer
    components={{
      CodeHeader,
      a: ChatMarkdownLink,
      img: () => null,
    }} />
}
