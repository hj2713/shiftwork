import { createClient } from '@supabase/supabase-js'
import { createRoot } from 'react-dom/client'
import { SignIn, finishSignIn } from './SignIn'
import { GoogleButton, SignInPage, SignInPrompt } from './SignInPage'
import './styles.css'

const projectUrl = import.meta.env.VITE_SUPABASE_URL
const publishableKey = import.meta.env.VITE_SUPABASE_PUBLISHABLE_KEY
const client = projectUrl && publishableKey ? createClient(projectUrl, publishableKey, {
  auth: { flowType: 'pkce', detectSessionInUrl: false },
}) : undefined

createRoot(document.getElementById('root')!).render(
  client ? (
    <SignIn client={client} callback={finishSignIn(client)} />
  ) : (
    <SignInPage>
      <SignInPrompt>
        <GoogleButton disabled />
        <p className="feedback" role="status">Google sign-in is unavailable right now.</p>
      </SignInPrompt>
    </SignInPage>
  ),
)
