import type { ReactNode } from 'react'

export function BrandMark() {
  return (
    <span className="brand__mark" aria-hidden="true"><i /><i /></span>
  )
}

export function SignInPage({ children }: { children: ReactNode }) {
  return (
    <main>
      <section className="sign-in" aria-labelledby="page-title">
        <div className="sign-in__panel">
          <header className="brand">
            <BrandMark />
            Shiftwork
          </header>
          <div className="sign-in__content" data-enter>
            {children}
          </div>
        </div>
        <div className="sign-in__art" aria-hidden="true" data-visual>
          <img src="/handoff.webp" alt="" width="1040" height="1300" fetchPriority="high" />
        </div>
      </section>
    </main>
  )
}

export function SignInPrompt({ children }: { children: ReactNode }) {
  return (
    <>
      <h1 id="page-title">Pick up where<br className="title-break" /> you left off.</h1>
      <p className="sign-in__description">A private workspace for your side project’s tasks, AI agents, and notes.</p>
      <div className="sign-in__actions">{children}</div>
    </>
  )
}

export function GoogleButton({ onClick, disabled, redirecting = false }: {
  onClick?: () => void
  disabled?: boolean
  redirecting?: boolean
}) {
  return (
    <button className="google-button" type="button" onClick={onClick} disabled={disabled}>
      <img src="/google-g.png" width="18" height="18" alt="" />
      {redirecting ? 'Connecting to Google…' : 'Sign in with Google'}
    </button>
  )
}
