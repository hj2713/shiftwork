package com.shiftwork.adapter.acp;

import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.domain.AcpModels.RuntimeEngineDescriptor;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ProviderKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Data-driven registry of supported Agent Client Protocol (ACP) engines and provider ToS routing guardrails.
 */
public final class AcpEngineRegistry {

	public record EngineSpec(
		String engineId,
		String displayName,
		ProviderKind provider,
		List<ConnectionAuthKind> supportedAuthKinds,
		List<BinaryCandidate> candidates,
		boolean supportsSessionResume,
		boolean experimental
	) {
		public record BinaryCandidate(String binary, List<String> args) {}

		public ResolvedCommand resolveInstalledCommand() {
			for (var candidate : candidates) {
				String resolved = ProcessUtils.resolveBinary(candidate.binary());
				if (resolved != null) {
					var command = new ArrayList<String>(1 + candidate.args().size());
					command.add(resolved);
					command.addAll(candidate.args());
					return new ResolvedCommand(resolved, List.copyOf(command));
				}
			}
			return null;
		}
	}

	public record ResolvedCommand(String binaryPath, List<String> argv) {}

	private static final List<EngineSpec> ORDERED_ENGINES;
	private static final Map<String, EngineSpec> ENGINES;

	static {
		var list = new ArrayList<EngineSpec>();
		list.add(new EngineSpec(
			"codex-acp",
			"Codex ACP",
			ProviderKind.OPENAI,
			List.of(ConnectionAuthKind.SERVER_API_KEY, ConnectionAuthKind.LOCAL_API_KEY,
				ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION, ConnectionAuthKind.CLOUD_SIWC_OAUTH),
			List.of(
				new EngineSpec.BinaryCandidate("codex-acp", List.of()),
				new EngineSpec.BinaryCandidate("codex", List.of("--acp"))
			),
			true,
			false
		));
		list.add(new EngineSpec(
			"claude-agent-acp",
			"Claude Code ACP",
			ProviderKind.ANTHROPIC,
			List.of(ConnectionAuthKind.SERVER_API_KEY, ConnectionAuthKind.LOCAL_API_KEY,
				ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION),
			List.of(
				new EngineSpec.BinaryCandidate("claude-agent-acp", List.of()),
				new EngineSpec.BinaryCandidate("claude-code-acp", List.of()),
				new EngineSpec.BinaryCandidate("claude", List.of("--acp"))
			),
			true,
			false
		));
		list.add(new EngineSpec(
			"agy-acp",
			"Antigravity / Gemini ACP",
			ProviderKind.GEMINI,
			List.of(ConnectionAuthKind.SERVER_API_KEY, ConnectionAuthKind.LOCAL_API_KEY,
				ConnectionAuthKind.LOCAL_ANTIGRAVITY_SUBSCRIPTION),
			List.of(
				new EngineSpec.BinaryCandidate("agy", List.of("acp", "--stdio")),
				new EngineSpec.BinaryCandidate("gemini", List.of("--acp"))
			),
			true,
			false
		));
		list.add(new EngineSpec(
			"hermes-acp",
			"Hermes ACP",
			ProviderKind.OPENAI,
			List.of(ConnectionAuthKind.SERVER_API_KEY, ConnectionAuthKind.LOCAL_API_KEY,
				ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION),
			List.of(
				new EngineSpec.BinaryCandidate("hermes-acp", List.of()),
				new EngineSpec.BinaryCandidate("hermes", List.of("acp"))
			),
			true,
			true
		));
		list.add(new EngineSpec(
			"openclaw-acp",
			"OpenClaw ACP",
			ProviderKind.OPENAI,
			List.of(ConnectionAuthKind.SERVER_API_KEY, ConnectionAuthKind.LOCAL_API_KEY,
				ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION),
			List.of(
				new EngineSpec.BinaryCandidate("openclaw-acp", List.of()),
				new EngineSpec.BinaryCandidate("openclaw", List.of("acp"))
			),
			true,
			true
		));
		list.add(new EngineSpec(
			"opencode-acp",
			"OpenCode ACP",
			ProviderKind.OPENAI,
			List.of(ConnectionAuthKind.SERVER_API_KEY, ConnectionAuthKind.LOCAL_API_KEY),
			List.of(
				new EngineSpec.BinaryCandidate("opencode", List.of("acp"))
			),
			true,
			true
		));
		ORDERED_ENGINES = List.copyOf(list);
		var map = new LinkedHashMap<String, EngineSpec>();
		for (var spec : ORDERED_ENGINES) {
			map.put(spec.engineId(), spec);
		}
		ENGINES = Map.copyOf(map);
	}

	private AcpEngineRegistry() {}

	public static Optional<EngineSpec> find(String engineId) {
		if (engineId == null || engineId.isBlank()) {
			return Optional.empty();
		}
		return Optional.ofNullable(ENGINES.get(engineId.strip()));
	}

	public static String defaultEngineIdFor(ProviderKind provider) {
		if (provider == null) {
			return "codex-acp";
		}
		return switch (provider) {
			case OPENAI, CUSTOM_OPENAI_COMPATIBLE, MANUAL -> "codex-acp";
			case ANTHROPIC -> "claude-agent-acp";
			case GEMINI -> "agy-acp";
		};
	}

	public static String resolveEngineId(ProviderKind provider, String requestedEngineId) {
		if (requestedEngineId != null && !requestedEngineId.isBlank()) {
			return requestedEngineId.strip();
		}
		return defaultEngineIdFor(provider);
	}

	/**
	 * Provider ToS guardrail: consumer Claude and Antigravity/Gemini subscriptions must only run
	 * on user-paired local runners, never via server/cloud OAuth token transport.
	 */
	public static boolean isConsumerOAuthForbiddenOnServer(ConnectionAuthKind authKind) {
		return authKind == ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION
			|| authKind == ConnectionAuthKind.LOCAL_ANTIGRAVITY_SUBSCRIPTION;
	}

	public static boolean requiresLocalRunner(EngineSpec spec, ConnectionAuthKind authKind) {
		if (authKind != null) {
			return switch (authKind) {
				case LOCAL_CHATGPT_SUBSCRIPTION, LOCAL_CLAUDE_SUBSCRIPTION, LOCAL_ANTIGRAVITY_SUBSCRIPTION,
					LOCAL_API_KEY -> true;
				case SERVER_API_KEY, CLOUD_SIWC_OAUTH, MANUAL_HANDOFF -> false;
			};
		}
		return spec != null && !spec.supportedAuthKinds().contains(ConnectionAuthKind.SERVER_API_KEY);
	}

	public static List<RuntimeEngineDescriptor> catalog() {
		var list = new ArrayList<RuntimeEngineDescriptor>(ORDERED_ENGINES.size());
		for (var spec : ORDERED_ENGINES) {
			boolean availableOnServer = spec.resolveInstalledCommand() != null
				&& !spec.supportedAuthKinds().stream().allMatch(AcpEngineRegistry::isConsumerOAuthForbiddenOnServer);
			boolean requiresLocalRunner = spec.supportedAuthKinds().stream()
				.noneMatch(kind -> kind == ConnectionAuthKind.SERVER_API_KEY || kind == ConnectionAuthKind.CLOUD_SIWC_OAUTH);
			list.add(new RuntimeEngineDescriptor(
				spec.engineId(),
				spec.displayName(),
				spec.provider(),
				spec.supportedAuthKinds(),
				availableOnServer,
				requiresLocalRunner,
				spec.supportsSessionResume(),
				spec.experimental()
			));
		}
		return List.copyOf(list);
	}
}
