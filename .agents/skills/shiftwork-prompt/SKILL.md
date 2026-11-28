---
name: shiftwork-prompt
description: Turn a rough Shiftwork idea into a copy-ready engineering or product prompt. Use when the user wants the prompt itself. For a request to do the work, carry out that request directly.
---

# Refine a Shiftwork prompt

Read the [product overview](../../../README.md), [project status](../../../docs/planning/STATUS.md), and the relevant [PRD](../../../docs/index.html#prd-heading). For architecture, check the [backend guide](../../../backend/README.md) and [decision record](../../../docs/planning/DECISIONS.md).

Give the user:

1. A short explanation of what they are trying to do and where it fits.
2. Questions only for choices that would materially change the task. Use confirmed product context and treat any suggested default as a proposal.
3. One copy-ready Markdown prompt with the goal, the relevant requirement IDs, known boundaries, and checks that show the work is done.

For AI connections, identify what the provider must officially support. For material changes, tell the next agent to follow `AGENTS.md` and keep the project status, decisions, dashboard, and shared Supermemory current.

Return the prompt for the user. Wait for a request to carry it out.
