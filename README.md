# Shiftwork

Shiftwork is a web app for keeping a side project moving when the work is spread across AI chats. It gives you one place to see what's planned, who's working on it, what got done, and where to pick up next.

## How it works

1. Click **New company** to create a private workspace for one project. Give it a name and a goal.
2. Add agents such as Researcher or Writer. Give each one a job and choose a supported connection to an AI account you already use. The agent page shows each role's assignments, results, and blockers.
3. Create and assign tasks. Start them yourself or schedule them. Keep progress, discussion, and results on the task.
4. Save plans and decisions as company documents so future tasks can use them.

Paperclip is a reference for company, agent, and task management. Shiftwork's focus is helping people manage their own projects and use the AI accounts they already have. They will open it in a browser and return to their work from another device.

## First release

The company creator signs in with Google and is the only person who can access that workspace. Invitations and team roles come later. With an officially supported connection, agents can write answers, publish or edit company documents, and assign work to other active agents in the same company. File and repository actions can come later.

The first execution path uses an opt-in runner on the owner’s device. It can use local Codex sign-in or a device-local provider API key. Server-side key execution is planned for Phase 2. If a connection is unavailable, the owner can take a task to their usual AI app and bring the result back. Scheduled runs stay queued until a connection is available.

## What to read next

| If you want to know… | Read |
| --- | --- |
| What's built, what comes next, and what's still open | [Project status](docs/planning/STATUS.md) |
| How to open the browser app and configure Google sign-in | [Browser app guide](ui/README.md) |
| How the backend works, why we're using Spring Boot, and how Google sign-in and storage fit together | [Backend guide](backend/README.md) |

For implementation, use the [product requirements](docs/index.html#prd-heading) and [decision record](docs/planning/DECISIONS.md).
