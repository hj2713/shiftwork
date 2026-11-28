# Project status

Updated November 28, 2026.

The Java backend checks Supabase sessions, returns the caller's profile, and lets a signed-in user create, list, open, and update private companies (`ORG-01`, `ORG-04`, `ORG-05`, `ORG-09`). Company creation saves the name, optional goal, and owner membership, `PATCH /api/companies/{companyId}` updates the owned company's name and goal, and `GET /api/companies/{companyId}` includes workspace overview summary counts (`agentCount`, `taskCount`, `documentCount` defaulting to `0` until those tables exist). The browser app starts Google sign-in, saves onboarding profiles via `/api/me/profile`, routes zero-company users to the **New company** creation flow, and renders the multi-workspace shell (`Overview`, `Tasks`, `Agents`, `Docs`, `Settings`) with a top-left company switcher, `/companies/:companyId` URL routing, missing/unauthorized fallback, and Company settings (`PATCH /api/companies/{companyId}` with graceful `405`/`501` fallback) (`ORG-01`, `ORG-04`, `ORG-05`, `ORG-09`). Tasks, agents, and company documents are planned next. [Browser app guide](../../ui/README.md)

All 21 backend tests passed from the shared root test suite, including four `CompanyController` web tests, seven integration tests with Docker-backed PostgreSQL, and two legacy workspace model tests. Spring verified signed test tokens using a test issuer's JWKS and rejected invalid signatures, issuers, audiences, and expired tokens. The integration tests also checked the browser origin allowlist (`GET`, `POST`, `PUT`, `PATCH`), profile persistence, company updates and validation, two-account company isolation on read and update, and rollback when a company cannot save its owner membership. [Backend tests](../../backend/README.md#backend-tests)

The UI production build (`npm --prefix ui run build`) passed with zero TypeScript or Vite errors. Headless Chrome checks at desktop (`1440×900`) and mobile (`390×844`) viewports against the built `ui/dist` with stubbed Auth and stateful `/api` endpoints verified the empty-company **New company** flow, creating and switching between two companies, reloading `/companies/{id}`, Company settings `405` fallback and `PATCH` persistence across reload, missing-company fallback, mobile drawer navigation, and Sign out returning to `/`. A live browser check against the running Java `PATCH /api/companies/{companyId}` endpoint and a live Google sign-in through hosted Supabase remain pending.

## Build order

| Stage | What to build | How we'll know it works |
| --- | --- | --- |
| 0. Repo setup | Initial backend, migrations, local database, and health endpoint. | The local database and health check ran. |
| 1. Company workspace | Build the backend and verify Google sign-in. Add private companies, named agent roles, tasks, company docs, manual handoff, and scheduling. Check provider support in parallel. | An owner can reopen a company and see their saved work. Other users are denied access. A due task waits if there is no connection. |
| 2. Connected agents | Connect the first officially supported provider. Run tasks, save answers, let agents publish or edit docs, and let them assign work within the company. | An agent does real work, saves its result, and can hand work to another active agent. The owner can see what happened. |
| 3. Teamwork | Add invitations and team roles. Revisit search and other team controls as needed. | An invited person can access the right company and loses access when removed. |
| Later | Add more verified providers, useful app connections, and other improvements based on use. | Each addition supports a workflow users can finish from the web app. |

The first public release can ship task tracking and manual handoff if a subscription connection takes longer. Before public launch, verify the production checks in the [backend guide](../../backend/README.md#what-production-ready-means).

## Decisions still open

- Which provider supports the hosted subscription workflow and which plans qualify. [Provider research](../guides/AI-CONNECTIONS.md)
- Which project information agents need by default and how they should handle provider failures or exhausted usage. The [agent communication and context research](../doubts/choices/004-agent-communication-and-context.md) compares protocols and SDKs and proposes a two-agent handoff. Context visibility, retry behavior, and hosted provider access still need practical checks.
- Which services will host the browser app and backend, and what traffic the launch should handle.

The [dashboard](../index.html) tracks implementation requirements and their checks.
