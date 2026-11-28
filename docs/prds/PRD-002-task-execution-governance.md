# PRD-002 · Tasks, runs, and project docs

Plan work, assign it to an agent, and keep the result with the task so the project's progress is easy to follow. A run is one attempt by an agent to do a task.

This is planned. Task management can come first. A real run needs a supported connection from [PRD-003](PRD-003-collaboration-ecosystem.md).

## First workflow

| ID | What we’re building | How we’ll check it |
| --- | --- | --- |
| RUN-01 | Create, edit, assign, and track tasks. The owner can assign manually. A connected agent can suggest work or assign it directly to any active agent in its company. Let the owner take a task brief to an AI app by hand. | Task details survive a reload. The owner can take the brief out and record a result without a connection. An agent can assign within its company. A paused agent or an agent from another company cannot receive an agent assignment. |
| RUN-02 | Allow one active run per task and keep its history. | Two starts at the same time create one active run. |
| RUN-03 | Let the owner start an assigned task on demand or schedule it. Keep a due task queued if a connection is unavailable. | Work starts at the scheduled time when it is eligible. It stays queued without a connection and starts only once when it can run. A paused agent cannot start work. |
| RUN-04 | Send the task to the AI account linked to the agent. The first workflow returns a written answer or a project document. | The task shows that the run started, followed by the written result or an error. |
| RUN-06 | Save run history and results in the cloud. Let the owner create and edit project docs and link them to tasks. Connected agents can publish or edit company docs directly. | The result and linked docs remain after reopening the app. The task shows whether the result came from a connected run or a person. The doc records who added or changed it. |
| RUN-08 | Keep the agent’s report separate from the task’s status. | If an agent reports completion or a blocker, the report appears on the task and the user can still review or update the task. |
| RUN-09 | Show blocked work and work that still needs review. | If an expected result is missing, the task does not appear accepted. A user can accept the result or ask for changes. |
| RUN-12 | Keep each company’s work private and record who took important actions. | The history shows who started a run or changed a task. A user from another company cannot view or change the records. |

## Later

| ID | What we’re building | How we’ll check it |
| --- | --- | --- |
| RUN-05 | Give an agent access to the files or repository needed for a task when that workflow is supported. | The run can access the files chosen for it. A subtask does not pick up unfinished changes unless they were shared with it. |
| RUN-07 | Let a user review and approve a specific version of a plan. | Changing an approved plan requires a new approval for that version. |
| RUN-10 | Let a user stop or retry work, within what the provider can do. | A retry appears as a new attempt. The app shows when it cannot confirm that remote work stopped or that repeating an action is safe. |
| RUN-11 | Show usage or cost when the provider reports it. Add budget controls where they can be enforced. | Unknown cost is shown as unknown. Repeated usage updates are counted once. |

Check that scheduled work uses the right time zone and that repeated events do not start duplicate work. Record who assigned a task and which company document an agent changed.

For the first connected demo, start or schedule an assigned task, save a written result, have an agent publish or edit a doc, and hand a task to another active agent. For the manual workflow, take a brief to an AI app and save the result yourself. In both cases, find the work after signing back in.
