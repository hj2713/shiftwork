# Connecting AI accounts

The goal is to let a person use an AI plan they already pay for when the provider supports it. In Shiftwork, they give an agent a name and a job, then choose one of their supported connections. The same account could power more than one role if the provider allows it.

Signing into Shiftwork is a separate step. Google sign-in identifies the person. An AI connection gives Shiftwork permission to send work to a provider on that person's behalf.

## What the providers allow today

Checked on November 28, 2026. No provider connection has been tested in Shiftwork.

| Service | What it means for Shiftwork |
| --- | --- |
| ChatGPT / Codex | OpenAI lets approved apps use a person's ChatGPT allowance for eligible requests. OpenAI directs remotely hosted apps to its interest form. It has separate instructions for open-source and locally hosted tools. Shiftwork still needs to confirm eligibility for its hosted app and the tasks we want it to run. [OpenAI developer guide](https://developers.openai.com/siwc/token-sharing-open-source) · [Request access](https://developers.openai.com/siwc/request-client-id) |
| Claude | Anthropic says third-party developers cannot offer Claude.ai login in their own apps or route requests through personal plan credentials on users' behalf. It separately describes conditions for hosting the published Claude Code binary and having the user sign in directly through Anthropic. Check with Anthropic before treating that option as a fit. The Claude API has its own credentials. [Claude Code policy](https://code.claude.com/docs/en/legal-and-compliance) · [Claude API documentation](https://platform.claude.com/docs/en/api/overview) |
| Gemini | Google documents separate Gemini API access and billing under Google Cloud. Its Google AI plans describe benefits in Google's own products. We have no confirmed route for Shiftwork to spend a user's Google AI plan allowance on cloud runs. [Gemini API billing](https://aistudio.google.com/docs/billing) · [Google AI plans](https://one.google.com/about/google-ai-plans/) |
| Antigravity | Google's consumer terms prohibit third-party tools from using Antigravity sign-in. Google also says that wrapping its headless CLI in a third-party app is unsupported under consumer plans. A Gemini API connection would be a separate integration. [Antigravity FAQ](https://antigravity.google/docs/faq/) · [Antigravity terms](https://www.antigravity.google/terms) |

## What we need to prove first

Start with whichever provider officially supports the hosted workflow. Show that Shiftwork can send one assigned task, save its result, explain whose allowance or billing it uses, and stop using the connection when the person revokes it. If eligibility changes or a plan runs out, the task should show what happened.

If a plan cannot connect, the first version will still track work. A person can copy a task brief, do the work in their AI app, and save the result on the Shiftwork task. Scheduled work stays queued until a connection is available. [First release](../../README.md#first-release)

> **Execution architecture alignment (`D-132`):** Shiftwork drives native vendor runtimes through **Universal ACP** (`codex-acp`, `claude-agent-acp`, `agy acp` / `gemini --acp`) plus `shiftwork-mcp` for both API keys and subscriptions. Consumer subscriptions (Claude, Antigravity/Gemini consumer OAuth, local ChatGPT device auth) are routed **strictly** to the user's paired local runner inside isolated `0o700` per-run credential sandboxes, while API keys and approved OpenAI SIWC can run locally or in hosted cloud sandboxes. See [Choice 007](../doubts/choices/007-coding-harness-workspaces-and-verification.md).
