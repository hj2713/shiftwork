import { useState } from 'react'
import { MarkdownTextPrimitive, type CodeHeaderProps } from '@assistant-ui/react-markdown'
import remarkGfm from 'remark-gfm'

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
  return <MarkdownTextPrimitive className="chat-markdown" remarkPlugins={[remarkGfm]} defer
    components={{
      CodeHeader,
      a: ({ href, children }) => <a href={href} target="_blank" rel="noopener noreferrer">{children}</a>,
      img: () => null,
    }} />
}
