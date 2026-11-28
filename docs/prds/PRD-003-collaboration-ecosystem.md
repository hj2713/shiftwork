# PRD-003 · AI connections and teamwork

Connect AI accounts people already use so named agents can work together in a cloud company. ChatGPT, Claude, Gemini, and Antigravity are candidates. Each connection depends on what the provider supports for a hosted app, including which plans permit it and whether work can continue when the user is away.

AI provider connections and cloud deployment are planned.

## First workflow

| ID | What we’re building | How we’ll check it |
| --- | --- | --- |
| EXT-02 | Let a person connect one supported account through an official method and choose it for an agent. | An agent uses the connection selected for it. Editing the agent’s settings cannot grant it access to someone else’s account. A user can see when reconnection is needed. |
| EXT-03 | Keep connection secrets private and record who authorized the connection. | Secrets stay out of screens, logs, and task history. Removing access stops new runs through that connection. |
| EXT-08 | Run Shiftwork as a web app and keep company data, run results, and project docs in the cloud. | A user can open the app from another browser and see the same work. A verified provider run can start without software installed on the user's computer. |
| EXT-09 | Verify each provider before offering it in the app. | For each supported connection, document setup, eligible plans, any separate charges, what runs can do, and how expired or revoked access behaves. Verify a real task from Shiftwork’s hosted environment. |

Start with whichever provider officially supports the hosted workflow, and prove one connection end to end. A paid chat plan, an API key, and permission for a hosted app to run work are separate things to check for each provider. Until a connection is available, users can take tasks to their own AI apps and save the results in Shiftwork. The longer-term goal is for a company to mix supported accounts from different providers.

## Later

| ID | What we’re building | How we’ll check it |
| --- | --- | --- |
| EXT-01 | Connect useful work apps, such as a code host or ticket tracker, with controls for what an agent may do. | Allowed actions work, approval requests wait, and forbidden actions are blocked. |
| EXT-05 | Add comments, version history, and restore for project documents. | A user can see what changed and restore an older version while keeping the history. |
| EXT-06 | Consider exporting and reusing company setup or project content. | If we build it, the user can see which records will move and what conflicts need attention before importing. |

If people share a connection (`EXT-02`), its owner should see who can use it and be able to remove that permission. The rules for sharing are open.

`EXT-04` (skill stores and evaluations) and `EXT-07` (public plugins and external runtime extensions) retain their old IDs for reference. They are outside the current Shiftwork plan. Other ideas from Paperclip are in the [feature list](../planning/FEATURES.md).
