package com.shiftwork.guardrails;

/**
 * Central input/prompt guardrails applied across all agent runs (Chat and Task).
 */
public final class PromptGuardrails {

	private static final String WORKSPACE_AND_OUTPUT_RULES = """
		## Output & Workspace Guardrails
		- Never expose internal filesystem, storage, or git worktree paths (such as `/Users/.../worktrees/...`, `data/storage/...`, or `~/.shiftwork/...`) in user-facing replies.
		- Refer to created or modified files strictly by their relative path within the project (for example, `index.html` or `src/App.tsx`).
		- Never echo credentials, API keys, capability tokens, or internal environment variables.""";

	private PromptGuardrails() {}

	/**
	 * Appends global Shiftwork prompt guardrails to compiled agent instructions.
	 */
	public static String apply(String compiledInstructions) {
		String base = compiledInstructions == null ? "" : compiledInstructions.strip();
		if (base.isEmpty()) {
			return WORKSPACE_AND_OUTPUT_RULES;
		}
		if (base.contains("## Output & Workspace Guardrails")) {
			return base;
		}
		return base + "\n\n" + WORKSPACE_AND_OUTPUT_RULES;
	}
}
