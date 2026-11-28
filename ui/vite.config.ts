import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

export default defineConfig(({ mode }) => {
  const { VITE_SUPABASE_PUBLISHABLE_KEY: key, VITE_SUPABASE_URL: projectUrl } = loadEnv(mode, '.', 'VITE_SUPABASE_')
  if (key && !/^sb_publishable_[\w-]+$/.test(key)) {
    throw new Error('VITE_SUPABASE_PUBLISHABLE_KEY must be a Supabase publishable key starting with sb_publishable_.')
  }
  if (projectUrl && !/^https:\/\/[a-z0-9.-]+\/?$/i.test(projectUrl)
    && !/^http:\/\/(localhost|127\.0\.0\.1):[0-9]+\/?$/i.test(projectUrl)) {
    throw new Error('VITE_SUPABASE_URL must be the HTTPS origin of your Supabase project or a local HTTP origin.')
  }

  return {
    plugins: [react()],
    server: {
      host: 'localhost',
      port: 5173,
      strictPort: true,
      proxy: { '/api': 'http://localhost:8080' },
    },
  }
})
