package com.shiftwork.adapter;

import com.shiftwork.adapter.cli.AbstractCliAgentAdapter;
import com.shiftwork.adapter.cli.CliAdapterRegistry;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.adapter.cli.antigravity.AntigravityCliAdapter;
import com.shiftwork.adapter.cli.claude.ClaudeCliAdapter;
import com.shiftwork.adapter.cli.codex.CodexCliAdapter;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.RunFailureKind;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class CliAdapterTest {

	@Test
	void resolvesAllThreeCliAdaptersByKindAuthKindAndPathKey() {
		JsonMapper json = JsonMapper.builder().build();
		CliAdapterRegistry registry = new CliAdapterRegistry(List.of(
			new CodexCliAdapter(json),
			new ClaudeCliAdapter(json),
			new AntigravityCliAdapter()
		));

		assertEquals(CliKind.CODEX, registry.forAuthKind(ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION).orElseThrow().cliKind());
		assertEquals(CliKind.CLAUDE, registry.forAuthKind(ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION).orElseThrow().cliKind());
		assertEquals(CliKind.ANTIGRAVITY, registry.forAuthKind(ConnectionAuthKind.LOCAL_ANTIGRAVITY_SUBSCRIPTION).orElseThrow().cliKind());
		assertEquals(CliKind.CLAUDE, registry.forPathKey("claude").orElseThrow().cliKind());
		assertEquals(CliKind.ANTIGRAVITY, registry.forPathKey("antigravity").orElseThrow().cliKind());
		assertTrue(registry.forAuthKind(ConnectionAuthKind.SERVER_API_KEY).isEmpty());
	}

	@Test
	void sanitizesUrlsAndTokensFromCliErrorsAndClassifiesFailures() {
		String raw = "\u001B[31mOpening https://claude.com/oauth?code=secret123\u001B[0m\nError: 401 unauthorized login required";
		assertEquals("Error: 401 unauthorized login required",
			AbstractCliAgentAdapter.extractSanitizedError(raw, "fallback"));
		assertEquals(RunFailureKind.AUTH_EXPIRED, AbstractCliAgentAdapter.classifyCliError(raw));
		assertEquals(RunFailureKind.RATE_LIMITED_WINDOW, AbstractCliAgentAdapter.classifyCliError("HTTP 429 rate limit exceeded"));
		assertEquals(RunFailureKind.CONTEXT_TOO_LONG, AbstractCliAgentAdapter.classifyCliError("Prompt context too long"));
	}
}
