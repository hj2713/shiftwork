import { useEffect, useId, useRef, useState, type ComponentProps, type ReactNode } from 'react'
import { navigateTo } from './router'
import { errorMessage } from './workspaceData'

export function WorkspaceLink({ href, onClick, ...props }: ComponentProps<'a'> & { href: string }) {
  return <a href={href} {...props} onClick={(event) => {
    onClick?.(event)
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey
        || event.altKey || event.shiftKey || (props.target && props.target !== '_self')) return
    event.preventDefault()
    navigateTo(href)
  }} />
}

export function Dialog({ title, onClose, children, className }: {
  title: string; onClose: () => void; children: ReactNode; className?: string
}) {
  const id = useId()
  const ref = useRef<HTMLDialogElement>(null)

  useEffect(() => {
    const dialog = ref.current
    if (!dialog) return
    const trigger = document.activeElement
    dialog.showModal()
    return () => {
      dialog.close()
      if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus()
    }
  }, [])

  return <dialog ref={ref} className={className ? `work-dialog ${className}` : 'work-dialog'} aria-labelledby={id} aria-modal="true"
    onCancel={(event) => { event.preventDefault(); onClose() }}
    onClick={(event) => { if (event.target === event.currentTarget) onClose() }}>
    <div className="work-dialog__body">
      <header className="work-heading">
        <h2 id={id}>{title}</h2>
        <button type="button" className="action-button" onClick={onClose}>Close</button>
      </header>
      {children}
    </div>
  </dialog>
}

export function LoadError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return <div className="work-panel" role="alert">
    <p>{errorMessage(error)}</p>
    <button className="action-button" type="button" onClick={onRetry}>Try again</button>
  </div>
}

export function Badge({ value, tone }: { value: string; tone?: 'success' | 'warning' }) {
  return <span className={`work-badge${tone ? ` work-badge--${tone}` : ''}`}>{value}</span>
}

export function labelFor(code: string) {
  return code.slice(0, 1).toUpperCase() + code.slice(1).toLowerCase().replace(/[_-]/g, ' ')
}

export function codeDate(iso: string) {
  return new Date(iso).toLocaleString()
}

export function useAction() {
  const lock = useRef(false)
  const alive = useRef(true)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')

  useEffect(() => {
    alive.current = true
    return () => { alive.current = false }
  }, [])

  async function run<T>(action: () => Promise<T>, onSuccess?: (result: T) => void, failureMessage?: string) {
    if (lock.current) return
    lock.current = true
    setBusy(true)
    setMessage('')
    try {
      const result = await action()
      if (alive.current) onSuccess?.(result)
    } catch (error) {
      if (alive.current) setMessage(failureMessage ?? errorMessage(error))
    } finally {
      lock.current = false
      if (alive.current) setBusy(false)
    }
  }

  return { run, busy, message, setMessage }
}

export function ActionError({ message }: { message: string }) {
  return message ? <p className="feedback" role="alert">{message}</p> : null
}
