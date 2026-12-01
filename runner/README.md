# Shiftwork local runner

The runner pairs a device with Shiftwork, claims eligible work over an outbound HTTP connection, and sends back the written result. It uses Node.js 22 or newer and has no npm dependencies.

## Browser sign-in on macOS

With Node.js 22+ and the official Codex CLI already installed, open **Shiftwork Helper.app** in this folder from Finder. Keep it in the source checkout. In local Shiftwork, generate a runner pairing code and paste it into the helper’s browser page. Click **Connect ChatGPT** and complete the OpenAI sign-in in the browser. The helper starts polling after sign-in. Reopen it after a restart.

The helper uses a separate Codex home for each paired runner and explicitly requires the OS keyring. If the keyring is unavailable, the sign-in fails. The helper does not read or upload a Codex credential file. It stores its separate Shiftwork runner token in the owner-only `helper-runner.json` file. Re-pairing creates a distinct credential profile.

Once sign-in is complete, add a personal **Local ChatGPT subscription** in Shiftwork, select that runner, and save it as your default. New agents can reuse the default or select the saved connection explicitly. Test eligibility, model access, and token refresh with a live Codex account before shipping.

This launcher runs directly from a macOS checkout and connects to the local API on port 8080. It is a developer distribution artifact that assumes its dependencies are installed. A signed, bundled installer and live Keychain acceptance are still pending.

## Pair and start

Run these commands from the root of the Shiftwork checkout on the device that will run the task.

1. In Shiftwork, open **Settings → Local runners → Pair local runner** and generate a code.
2. Run `node runner/src/cli.mjs pair` and paste the code at the prompt. It defaults to `http://127.0.0.1:8080`. For a hosted deployment, pass its HTTPS API origin with `--url`.
3. Run `node runner/src/cli.mjs run` and keep it open. For a company-bound pairing code, the device only claims runs in that company.
4. In **Settings → Connections**, add a local connection for the selected provider and device. Set it as your default or select it in the agent’s runtime settings. Choose an active agent and click **Run test**.

Pairing saves the runner credential in `$XDG_CONFIG_HOME/shiftwork/runner.json`, or `~/.config/shiftwork/runner.json` when that variable is unset. On Unix, the file must be readable only by its owner. Revoke the device from Shiftwork when retiring it. Pair again after expiry.

## Connect a provider

| Mode | Device setup |
| --- | --- |
| Local ChatGPT subscription | Install the OpenAI Codex CLI and sign in using ChatGPT. Start the runner in an environment with the CLI on its PATH. |
| OpenAI API key | Set `OPENAI_API_KEY` in the runner process environment. |
| Anthropic API key | Set `ANTHROPIC_API_KEY` in the runner process environment. |
| Gemini API key | Set `GEMINI_API_KEY` in the runner process environment. |

For API-key modes, choose a provider-compatible model in the agent’s runtime settings or set `SHIFTWORK_OPENAI_MODEL`, `SHIFTWORK_ANTHROPIC_MODEL`, or `SHIFTWORK_GEMINI_MODEL` on the device. The local model override takes precedence.

The local subscription mode uses the CLI's existing sign-in and leaves its credentials on the device. It starts an ephemeral text-only session in a temporary directory with shell, web search and user configuration disabled. The API-key modes send text to the selected provider’s fixed HTTPS endpoint from the device. Provider keys are excluded from runner protocol requests. The runner returns a bounded text result and reports normalized errors. API-key responses use a completed text preview rather than token-by-token provider streaming.

## Verification

Run `npm --prefix runner test` from the repository root. The tests use provider fixtures and test credentials. Use manual handoff when an eligible device or connection is unavailable.

### Live acceptance check

Use a disposable company and a non-sensitive prompt. Pair and start this runner, save a local connection, and click **Run test**. Wait for **Test passed**, then open **Runs** and confirm the result persists after reload. A scheduled test also needs an enabled agent heartbeat and an assigned task with a due time. Stop the runner before the due time to confirm the task waits, restart it and check that the same run completes once. Revoke the runner from Settings when the check is finished.
