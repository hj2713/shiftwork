# Shiftwork browser app

## Preview the sign-in screen

From the repository root, with Node.js 22.12 or newer:

```sh
npm --prefix ui ci
npm --prefix ui run dev
```

Open [http://localhost:5173](http://localhost:5173). The screen renders without Auth settings and indicates when Google sign-in is unavailable.

## Connect Google sign-in

1. Configure a Google OAuth web client and enable Google in your development Supabase project. In Google Cloud, register the Supabase Auth callback URL shown in the provider settings. In Supabase Auth, add `http://localhost:5173/auth/callback` to the redirect allowlist. [Supabase Google setup](https://supabase.com/docs/guides/auth/social-sign-in/auth-google)
2. Copy `ui/.env.example` to `ui/.env.local`. Set `VITE_SUPABASE_URL` to the project origin and `VITE_SUPABASE_PUBLISHABLE_KEY` to its `sb_publishable_…` key. Restart Vite after editing the file.
3. Start [the backend with the same Supabase Auth project](../backend/README.md#use-hosted-supabase-auth-with-the-local-backend). Vite forwards `/api` to Spring Boot on port 8080.
4. Choose **Continue with Google**. After the PKCE callback, Shiftwork calls `GET /api/me` with the Supabase access token and shows the profile returned by Spring Boot. Refresh the home screen to check that the session survives, then choose **Sign out** and verify the sign-in screen returns.

## Build and serve

Run `npm --prefix ui run build` to type-check and build into `ui/dist`. Serve the browser app at the root of its HTTPS origin, route `/auth/callback` to `index.html`, and proxy `/api/*` to Spring Boot on that same origin. Forward the `Authorization` header through the proxy. Add the hosted `/auth/callback` URL to the Supabase redirect allowlist and supply the two public Vite variables when building.

<details>
<summary>Sign-in artwork prompt</summary>

ImageGen created [the sign-in artwork](public/handoff.webp) from this prompt.

> Use case: photorealistic-natural. Create a premium, photoreal editorial still life for the tall right-hand visual panel of the Shiftwork sign-in screen. Three broad strips of heavy folded paper, in violet, lilac and soft ivory, pass over and under each other in an ascending diagonal from bottom left to upper right. They form one crisp sculptural composition recalling an exchange or handoff. Freestanding physical studio set, viewed from slightly above, matte eggplant seamless backdrop, low-key lighting with hard-edged shadows and fine paper grain. Dark plum at all edges and a dim top margin. Center the sculpture with breathing room so it crops beautifully. Portrait 4:5 composition, art directed like a contemporary design magazine. No text, letters, marks, people, screens, generic desk props, or logos.

</details>
