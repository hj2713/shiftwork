# PRD-001 · Companies and agents

Create a private company for a side project, then manage its people and AI agents in one place.

The backend can identify a signed-in user, show their profile, and create, list, or open companies they own. The browser home screen starts Google sign-in and displays the signed-in user's profile from the backend. Hosted Google sign-in still needs a live check. The company screens and agent directory are planned.

A company is the workspace for one project. An agent is a named role in that workspace, such as Researcher or Developer. Give it a description and choose which supported AI connection it should use. The agent directory is the place to see each agent’s role, connection, assigned tasks, and recent work.

## First workflow

| ID | What we’re building | How we’ll check it |
| --- | --- | --- |
| ORG-01 | Use **New company** to create and name a private workspace. Switch between the companies you own. | The creator becomes the owner when the company is saved. Switching companies opens the right workspace. A user outside the company cannot open it. |
| ORG-02 | Add, edit, and pause an agent. Give it a name and description, then choose a supported connection when it is ready to work. | The agent’s setup survives a reload. A missing or disconnected account is visible. A paused agent starts no new work. |
| ORG-04 | Describe the company’s goal and show that goal with its tasks. | A person opening a task can see what project it belongs to and why the work matters. |
| ORG-05 | Show the company’s tasks, agent activity, and recent results. | The overview matches what was saved in the task and work history. |
| ORG-09 | Let people sign in with Google and open the private companies they own. | The hosted app offers Google sign-in. A signed-in user can see their own profile and companies. A second user cannot see the first user's private data. |

## Later

| ID | What we’re building | How we’ll check it |
| --- | --- | --- |
| ORG-03 | Add optional reporting relationships for teams that need them. | A user can see who reports to whom. The app rejects a loop in the reporting chain. |
| ORG-06 | Let owners choose which decisions, such as activating an agent, need approval. | When approval is enabled, the change waits for an authorized person. When it is off, the change can proceed. |
| ORG-07 | Keep conversations with agents and turn a conversation into a task. | The new task links to its conversation. The conversation is still available after a reload. |
| ORG-08 | Bring requests for human decisions into one place. | Each request opens the original work and keeps a record of the decision. |

Only the creator can use a company in the first release. When we add invitations and company search (`ORG-09`), check that a second person can join one company, cannot open or search another, and loses access when removed.

See [tasks and project docs](PRD-002-task-execution-governance.md) and [AI account connections](PRD-003-collaboration-ecosystem.md).
