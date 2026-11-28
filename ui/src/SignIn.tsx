import type { Session, SupabaseClient } from '@supabase/supabase-js'
import { useEffect, useState } from 'react'
import { ApiError, fetchProfile, saveOnboardingProfile } from './api'
import { navigateTo } from './router'
import { GoogleButton, SignInPage, SignInPrompt } from './SignInPage'
import type { Profile, ProjectType, WorkStyle } from './types'
import { WorkspaceFlow } from './WorkspaceFlow'

const callbackPath = '/auth/callback'

type ProfileResult = { profile: Profile } | { error: string }

export async function finishSignIn(client: SupabaseClient) {
  const url = new URL(window.location.href)
  if (url.pathname !== callbackPath) return ''

  window.history.replaceState(null, '', '/')
  const code = url.searchParams.get('code')
  if (!code || url.searchParams.has('error')) return 'Google sign-in was interrupted. Please try again.'

  try {
    const { error } = await client.auth.exchangeCodeForSession(code)
    if (!error) return ''
  } catch {
    // A failed exchange needs a fresh authorization code.
  }
  return 'Could not complete Google sign-in. Please try again.'
}

export function SignIn({ client, callback }: { client: SupabaseClient; callback: Promise<string> }) {
  const [session, setSession] = useState<Session | null>()
  const [error, setError] = useState('')
  const [redirecting, setRedirecting] = useState(false)

  useEffect(() => {
    let active = true
    let unsubscribe: (() => void) | undefined
    void callback.then((callbackError) => {
      if (!active) return
      setError(callbackError)
      const { data } = client.auth.onAuthStateChange((_event, currentSession) => {
        if (!active) return
        setSession(currentSession)
        setRedirecting(false)
      })
      unsubscribe = () => data.subscription.unsubscribe()
    })

    function resetRedirect(event: PageTransitionEvent) {
      if (event.persisted) setRedirecting(false)
    }

    window.addEventListener('pageshow', resetRedirect)
    return () => {
      active = false
      unsubscribe?.()
      window.removeEventListener('pageshow', resetRedirect)
    }
  }, [client, callback])

  useEffect(() => {
    if (session === null) {
      document.title = 'Shiftwork · Sign in'
    }
  }, [session])

  async function signIn() {
    setRedirecting(true)
    setError('')
    try {
      const { error: signInError } = await client.auth.signInWithOAuth({
        provider: 'google',
        options: { redirectTo: new URL(callbackPath, window.location.origin).href },
      })
      if (!signInError) return
    } catch {
      // The same retry works for a failed request or redirect.
    }
    setError('Could not start Google sign-in. Please try again.')
    setRedirecting(false)
  }

  if (session) {
    return <Account key={session.user.id} client={client} accessToken={session.access_token} />
  }

  return (
    <SignInPage>
      <SignInPrompt>
        <GoogleButton onClick={signIn} disabled={session === undefined || redirecting} redirecting={redirecting} />
        {session === undefined && <p className="feedback" role="status">Checking your session…</p>}
        {error && <p className="feedback" role="alert">{error}</p>}
      </SignInPrompt>
    </SignInPage>
  )
}

function Account({ client, accessToken }: { client: SupabaseClient; accessToken: string }) {
  const [result, setResult] = useState<ProfileResult>()
  const [savedProfile, setSavedProfile] = useState<Profile>()
  const [attempt, setAttempt] = useState(0)
  const [signingOut, setSigningOut] = useState(false)
  const [error, setError] = useState('')

  useEffect(() => {
    const controller = new AbortController()

    async function loadProfile() {
      try {
        const profile = await fetchProfile(accessToken, controller.signal)
        if (!controller.signal.aborted) setResult({ profile })
      } catch (err) {
        if (controller.signal.aborted) return
        const message =
          err instanceof ApiError
            ? err.message
            : 'Could not reach Shiftwork. Check your connection and try again.'
        setResult({ error: message })
      }
    }

    void loadProfile()
    return () => controller.abort()
  }, [accessToken, attempt])

  function retry() {
    setResult(undefined)
    setAttempt((previous) => previous + 1)
  }

  async function signOut() {
    setSigningOut(true)
    setError('')
    try {
      const { error: signOutError } = await client.auth.signOut({ scope: 'local' })
      if (signOutError) throw signOutError
      navigateTo('/', { replace: true })
    } catch {
      setError('Could not sign out. Please try again.')
    } finally {
      setSigningOut(false)
    }
  }

  const profile = savedProfile ?? (result && 'profile' in result ? result.profile : undefined)
  const profileError = result && 'error' in result ? result.error : undefined

  if (profile && !profile.onboardingCompleted) {
    return (
      <SignInPage>
        <ProfileSetup
          accessToken={accessToken}
          profile={profile}
          onSaved={setSavedProfile}
          onSignOut={signOut}
          signingOut={signingOut}
        />
      </SignInPage>
    )
  }

  if (profile && profile.onboardingCompleted) {
    return (
      <WorkspaceFlow
        accessToken={accessToken}
        profile={profile}
        onSignOut={signOut}
        signingOut={signingOut}
        signOutError={error}
      />
    )
  }

  return (
    <SignInPage>
      <div className="account">
        <h1 id="page-title">Your Shiftwork workspace</h1>
        {!result && <p className="sign-in__description" role="status">Loading your Shiftwork profile…</p>}
        {profileError && <p className="sign-in__description" role="alert">{profileError}</p>}
        <div className="account__actions">
          {profileError && <button className="action-button" type="button" onClick={retry}>Retry profile</button>}
          <button className="action-button" type="button" onClick={signOut} disabled={signingOut}>
            {signingOut ? 'Signing out…' : 'Sign out'}
          </button>
        </div>
        {error && <p className="feedback" role="alert">{error}</p>}
      </div>
    </SignInPage>
  )
}

function ProfileSetup({ accessToken, profile, onSaved, onSignOut, signingOut }: {
  accessToken: string
  profile: Profile
  onSaved: (profile: Profile) => void
  onSignOut: () => void
  signingOut: boolean
}) {
  const [displayName, setDisplayName] = useState(profile.displayName ?? '')
  const [projectType, setProjectType] = useState<ProjectType | ''>(profile.projectType ?? '')
  const [workStyle, setWorkStyle] = useState<WorkStyle | ''>(profile.workStyle ?? '')
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')

  useEffect(() => {
    document.title = 'Shiftwork · Profile setup'
  }, [])

  async function saveProfile(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setSaving(true)
    setError('')
    try {
      const savedProfile = await saveOnboardingProfile(accessToken, {
        displayName: displayName.trim(),
        projectType: projectType as ProjectType,
        workStyle: workStyle as WorkStyle,
      })
      onSaved(savedProfile)
    } catch (err) {
      setError(
        err instanceof ApiError
          ? err.message
          : 'Could not reach Shiftwork while saving your profile. Please try again.',
      )
      setSaving(false)
    }
  }

  return (
    <form className="account profile-setup" onSubmit={saveProfile}>
      <h1 id="page-title">Make this space yours.</h1>
      <p className="sign-in__description">A few details help Shiftwork shape a workspace around the way you work.</p>
      <label className="profile-field">What should we call you?
        <input required maxLength={120} autoComplete="name" value={displayName} onChange={(event) => setDisplayName(event.target.value)} />
      </label>
      <label className="profile-field">What are you building?
        <select required value={projectType} onChange={(event) => setProjectType(event.target.value as ProjectType)}>
          <option value="" disabled>Select a project type</option>
          <option value="SOFTWARE">Software</option><option value="BUSINESS">Business</option><option value="CREATIVE_PROJECT">Creative project</option><option value="RESEARCH">Research</option><option value="OTHER">Something else</option>
        </select>
      </label>
      <label className="profile-field">How do you like to work?
        <select required value={workStyle} onChange={(event) => setWorkStyle(event.target.value as WorkStyle)}>
          <option value="" disabled>Select a work style</option>
          <option value="STEP_BY_STEP">One step at a time</option><option value="PLAN_AHEAD">Plan ahead</option><option value="FLEXIBLE">Keep it flexible</option>
        </select>
      </label>
      <p className="profile-email">Signed in as {profile.email}</p>
      <button className="action-button profile-save" disabled={saving || signingOut}>
        {saving ? 'Saving your profile…' : 'Save and continue'}
      </button>
      <button type="button" className="text-button profile-signout" onClick={onSignOut} disabled={saving || signingOut}>
        {signingOut ? 'Signing out…' : 'Use a different Google account'}
      </button>
      {error && <p role="alert" className="feedback">{error}</p>}
    </form>
  )
}
