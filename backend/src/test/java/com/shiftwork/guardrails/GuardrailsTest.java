package com.shiftwork.guardrails;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GuardrailsTest {

	@Test
	void promptGuardrailsAppendsWorkspaceRulesOnce() {
		String once = PromptGuardrails.apply("You are a helpful agent.");
		assertTrue(once.contains("## Output & Workspace Guardrails"));
		assertTrue(once.contains("relative path"));
		assertEquals(once, PromptGuardrails.apply(once));
	}

	@Test
	void outputGuardrailsStripsInternalWorktreePaths() {
		String raw = "The retry worked. I saved [elon-musk.html](/Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/data/storage/workspaces/6be4c5a2-dd09-4834-9b6b-3c367e9a4340/worktrees/c76e8c46-1c6b-4b2f-bf06-32d27595d4cf/elon-musk.html) in the workspace.";
		assertEquals(
			"The retry worked. I saved `elon-musk.html` in the workspace.",
			OutputGuardrails.sanitizeUserFacingText(raw)
		);

		String bare = "Saved /Users/alice/.shiftwork/storage/workspaces/6be4c5a2-dd09-4834-9b6b-3c367e9a4340/worktrees/c76e8c46-1c6b-4b2f-bf06-32d27595d4cf/src/index.html";
		assertEquals(
			"Saved src/index.html",
			OutputGuardrails.sanitizeUserFacingText(bare)
		);
	}
}
