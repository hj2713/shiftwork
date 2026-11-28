# Backend guide

## Why one Spring Boot application

I recommend one Spring Boot application, with separate code for sign-in, companies, agents, tasks, documents, and provider connections. Each feature owns its rules and tests.

The running application has two Gradle modules. `:control-plane` contains the Spring Boot application and its feature packages. `:database` exposes repository interfaces and keeps database libraries, connection defaults, and Flyway migrations together.

Spring Boot fits because we can reuse working Java code for checking Supabase sessions, looking up profiles, and testing the API. It also gives us standard health checks and metrics through Actuator when we set up production monitoring. Keeping related features in one application makes changes such as assigning a task and recording who assigned it easier to keep consistent in one database transaction. [Spring Boot production features](https://docs.spring.io/spring-boot/reference/actuator/index.html)

One application can run as multiple copies behind a load balancer. To make that work, store shared state in Postgres and keep long-running AI work in a durable queue. A background worker picks up that work, and the app records progress so a restart does not lose it. If AI work and web traffic need different amounts of capacity, we can run API and worker processes independently from the same codebase. Measure real traffic before deciding to split a feature into its own service.

### What production-ready means

Before public launch, verify these in a hosted test environment:

- **Private data stays private.** Check access to every company's records and files on the server. Test with two unrelated accounts. Keep provider secrets protected and use HTTPS.
- **Work survives interruptions.** Restart the app during a scheduled run and check that the queue and its status survive. Test simultaneous starts, provider timeouts, and what happens when the provider may have received a request before contact was lost.
- **Operators can see and fix problems.** Monitor uptime, error rates, and queued work. Set alerts, back up data, and test restoring it. Check file storage and the database when testing recovery.
- **The service handles expected traffic.** Test sign-ins, task activity, and runs together. Measure response times, queue delays, and database connections. Pick launch capacity based on those results. [Supabase production checklist](https://supabase.com/docs/guides/deployment/going-into-prod)

These are design and launch checks. The current repo has not run them in a hosted environment.

## Sign-in and storage

| Component | Current development setup | Hosted plan |
| --- | --- | --- |
| Sign-in | The Supabase CLI starts an Auth service with its own database. | Supabase Auth handles Google sign-in and sessions. |
| App data | Docker Compose runs the separate Postgres database that holds Shiftwork profiles and daily activity. | Hosted Postgres will store profiles, companies, agents, tasks, text documents, and results. Each company's records are scoped to that company. |
| Files | File storage is an interface in the current backend. | Private cloud storage for uploads and downloadable results when a feature needs them. |

Docker Compose runs only the app database. It does not handle Google sign-in. We can manage hosted Auth and Postgres from the same Supabase dashboard, with separate projects for development and production. The browser app and Spring Boot backend still need their own hosting. [Supabase Auth](https://supabase.com/docs/guides/auth) · [Supabase database](https://supabase.com/docs/guides/database/overview)

For the first hosted release, set up a Google OAuth client, register Supabase's callback URL in Google Cloud, and enable Google as the only sign-in method in Supabase. The browser receives a Supabase session after Google verifies the user. An AI provider connection is a separate permission to run that user's work. [Google setup in Supabase](https://supabase.com/docs/guides/auth/social-sign-in/auth-google) · [AI connections](../docs/guides/AI-CONNECTIONS.md)

## How the current code works

The Java 25 server starts in `ShiftworkApplication.java`. Spring Boot loads the settings and registers the web API. Flyway applies numbered database changes, and jOOQ runs the database queries. [Entry point](control-plane/src/main/java/com/shiftwork/ShiftworkApplication.java) · [Server settings](control-plane/src/main/resources/application.yml) · [Database settings](database/src/main/resources/shiftwork-database.yml) · [Migrations](database/src/main/resources/db/migration/)

| Location | What is there now |
| --- | --- |
| `control-plane` | `api` serves the health endpoint, `auth` checks sessions and handles profiles, and `company` creates, lists, and opens private workspaces. |
| `database` | The public `UserRepository` and `CompanyRepository` interfaces, their package-private PostgreSQL implementations, and the Flyway SQL migrations. |

When a browser calls `GET /api/me`, it sends its Supabase access token. `AuthSecurityConfiguration` checks the token signature, issuer, audience, expiry, and required user and session IDs. `CurrentUserController` calls `CurrentUserService`, which uses `UserRepository` to save or read the caller's profile and record that day's activity. The app database stores the profile and daily counts in `shiftwork_auth.users` and `shiftwork_auth.user_activity_days`. Supabase Auth manages sign-in details and sessions. A different Auth project changes the issuer, so moving existing accounts between projects requires a plan to preserve their profile links. [Auth code](control-plane/src/main/java/com/shiftwork/auth/) · [Profile migration](database/src/main/resources/db/migration/V2__human_accounts.sql)

### Private company API

All four endpoints use the same Supabase bearer token as `/api/me`.

| Endpoint | Result |
| --- | --- |
| `POST /api/companies` | Accepts `name` and optional `goal`. Creates the caller's profile if needed, saves the company and owner membership in one transaction, and returns `201` with the company and its `Location`. |
| `GET /api/companies` | Returns the caller's companies, newest first. |
| `GET /api/companies/{companyId}` | Returns a company the caller owns along with its workspace overview summary counts (`agentCount`, `taskCount`, `documentCount`). Returns `404` when the caller has no access or the company is missing. |
| `PATCH /api/companies/{companyId}` | Accepts `name` and optional `goal`. Updates the company if the caller owns it and returns `200` with the updated profile, or `404` when missing or not owned. |

### Adding database operations

Feature controllers and workers call services. Services call repository methods that express the operation and take the IDs needed to scope it. PostgreSQL implementations own SQL, transactions, and mapping from SQL records to Java values. The architecture tests check that feature code uses repositories through its owning service and that database technology stays in `:database`.

Add each schema change as a new migration under `database/src/main/resources/db/migration/`, preserving migrations that have already run. Local and hosted PostgreSQL use the same interfaces, SQL, and migrations. A new database engine would supply its own repository implementations and schema migrations and needs a data migration that preserves the same guarantees. [Decision record](../docs/planning/DECISIONS.md)

## Backend tests

All backend tests and their fixtures live under [src/test/java/com/shiftwork](src/test/java/com/shiftwork/). Use the feature package for focused tests and `integration` for tests that start the full application. The root Gradle test suite also checks the legacy workspace domain model through a test-only dependency.

From `backend/`, run `./gradlew test` for the full suite or `./gradlew test --tests 'com.shiftwork.auth.*'` for a package. Start Docker Desktop to run the PostgreSQL integration tests. Gradle writes the combined report to `build/reports/tests/test/index.html`.

## Run the current backend locally

Start Docker Desktop. From the repository root, start the app database. For an email sign-in test, also generate a local signing key on the first run and start the Supabase CLI stack.

```bash
docker compose up -d --wait
test -e supabase/signing_keys.json || (
  umask 077
  printf '[]\n' > supabase/signing_keys.json
  supabase gen signing-key --algorithm ES256 --append
)
supabase start
```

The app database uses port `54322`. The CLI stack has its own database on `54332` and serves Auth at `http://127.0.0.1:54321/auth/v1`.

From `backend/`, run tests or start the server.

```bash
./gradlew test
./gradlew :control-plane:bootRun
```

With the server running, the health check should return HTTP 200 and the profile request without a token should return HTTP 401.

```bash
curl -i http://localhost:8080/api/health
curl -i http://localhost:8080/api/me
```

<details>
<summary>Test local email sign-in from the terminal</summary>

This is a developer test for the existing backend. The first hosted version will offer Google sign-in.

Use the publishable key reported by `supabase status` or the local anon key on older CLI versions. These commands use `jq` to format the requests.

```bash
SHIFTWORK_AUTH_URL=http://127.0.0.1:54321/auth/v1
read -r SHIFTWORK_AUTH_CLIENT_KEY
SHIFTWORK_TEST_EMAIL=developer@example.test
read -rs SHIFTWORK_TEST_PASSWORD

jq -n --arg email "$SHIFTWORK_TEST_EMAIL" --arg password "$SHIFTWORK_TEST_PASSWORD" \
  '{email:$email,password:$password,data:{display_name:"Shiftwork Developer"}}' |
  curl --fail-with-body -sS "$SHIFTWORK_AUTH_URL/signup" \
    -H "apikey: $SHIFTWORK_AUTH_CLIENT_KEY" -H 'Content-Type: application/json' --data-binary @-
```

Open the local test email inbox at `http://127.0.0.1:54324` and click the confirmation link. After confirmation, the link redirects to the planned frontend on port `5173`. You can continue with the terminal test while the frontend is absent.

```bash
SHIFTWORK_TEST_TOKEN=$(
  jq -n --arg email "$SHIFTWORK_TEST_EMAIL" --arg password "$SHIFTWORK_TEST_PASSWORD" \
    '{email:$email,password:$password}' |
    curl --fail-with-body -sS "$SHIFTWORK_AUTH_URL/token?grant_type=password" \
      -H "apikey: $SHIFTWORK_AUTH_CLIENT_KEY" -H 'Content-Type: application/json' --data-binary @- |
    jq -er '.access_token'
)
curl --fail-with-body -sS http://localhost:8080/api/me -H "Authorization: Bearer $SHIFTWORK_TEST_TOKEN"
unset SHIFTWORK_TEST_TOKEN SHIFTWORK_TEST_PASSWORD SHIFTWORK_AUTH_CLIENT_KEY
```

</details>

### Use hosted Supabase Auth with the local backend

Copy `backend/.env.example` to `backend/.env` if you have not created it yet. Set `SHIFTWORK_AUTH_ISSUER_URI` to `https://<project-ref>.supabase.co/auth/v1` and keep the local PostgreSQL connection for this test. On a fresh Compose database, use the database owner's username (`supabase_admin` by default) so Flyway can apply migrations. If the frontend calls Spring Boot directly from another origin, set `SHIFTWORK_WEB_ORIGIN` to the frontend origin, such as `http://localhost:5173`. A same-origin `/api` proxy needs no extra setting.

From the repository root, start PostgreSQL and export `.env` before starting Spring Boot. Vite and Spring Boot are separate processes.

```bash
docker compose --env-file backend/.env up -d --wait
set -a
source backend/.env
set +a
cd backend
./gradlew :control-plane:bootRun
```

Supabase Auth signs access tokens and publishes the public keys Spring uses to verify them. The backend accepts ES256 or RS256 and requires an `authenticated` audience. After a Google sign-in, the frontend sends `Authorization: Bearer <Supabase access token>` to `GET /api/me`. A `200` with the user's profile verifies that Spring accepted the issued token and persisted the user locally. [Spring Security resource server](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html) · [Supabase token signing keys](https://supabase.com/docs/guides/auth/signing-keys)

### Where credentials belong

| Value | Location |
| --- | --- |
| Google OAuth Client ID and Client Secret | Google provider settings in the Supabase dashboard. |
| Supabase project URL and `sb_publishable_…` key | Frontend configuration. A publishable key is visible to browser users. |
| `SHIFTWORK_AUTH_ISSUER_URI` | Backend environment. This is a URL and can be shared with developers. |
| PostgreSQL username and password | Where the backend runs. For local development use the ignored `.env` file. For hosted deployment use the platform's secret manager and expose the values only to the backend workload. |
| Supabase `sb_secret_…` or legacy `service_role` key | Reserved for privileged Supabase API operations. The current backend uses the public signing keys and a JDBC connection, so this flow needs neither credential. |

For hosted Postgres, configure `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` in the server environment. Use a backend workload identity with access to the specific database secret and restrict access for individual employees through IAM roles. Flyway applies the migrations to the configured database when the server starts. [Supabase API keys](https://supabase.com/docs/guides/getting-started/api-keys) · [Supabase database connections](https://supabase.com/docs/guides/database/connecting-to-postgres) · [AWS Secrets Manager access control](https://docs.aws.amazon.com/secretsmanager/latest/userguide/auth-and-access.html)
