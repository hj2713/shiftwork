package com.shiftwork.domain;

import java.util.List;

public record RuntimeCapabilities(
	boolean supportsStreaming,
	boolean supportsToolUse,
	boolean supportsVision,
	boolean supportsThinkingEffort,
	boolean supportsCancel,
	boolean supportsResumeSession,
	boolean supportsWebSearch,
	boolean supportsCostReporting,
	boolean requiresLocalRunner,
	boolean requiresStoreFalse,
	boolean supportsSystemRoleItem,
	boolean supportsHostedMcp,
	boolean supportsFileUpload,
	List<String> supportedModels
) {
	public RuntimeCapabilities {
		supportedModels = List.copyOf(supportedModels);
	}

	public static RuntimeCapabilities forMode(ProviderKind provider, ConnectionAuthKind authKind) {
		boolean apiProvider = provider == ProviderKind.OPENAI || provider == ProviderKind.ANTHROPIC
			|| provider == ProviderKind.GEMINI;
		boolean local = authKind == ConnectionAuthKind.LOCAL_API_KEY || authKind.isLocalCliSubscription();
		boolean subscription = authKind.isLocalCliSubscription() || authKind == ConnectionAuthKind.CLOUD_SIWC_OAUTH;
		boolean manual = authKind == ConnectionAuthKind.MANUAL_HANDOFF;
		boolean supported = switch (authKind) {
			case MANUAL_HANDOFF -> provider == ProviderKind.MANUAL;
			case CLOUD_SIWC_OAUTH, LOCAL_CHATGPT_SUBSCRIPTION -> provider == ProviderKind.OPENAI;
			case LOCAL_CLAUDE_SUBSCRIPTION -> provider == ProviderKind.ANTHROPIC;
			case LOCAL_ANTIGRAVITY_SUBSCRIPTION -> provider == ProviderKind.GEMINI;
			case LOCAL_API_KEY, SERVER_API_KEY -> apiProvider;
		};
		if (!supported) {
			throw new IllegalArgumentException("Unsupported provider and authentication combination");
		}
		boolean metered = !manual && !subscription;
		boolean webSearch = provider == ProviderKind.OPENAI && authKind == ConnectionAuthKind.SERVER_API_KEY;
		return new RuntimeCapabilities(!manual, !manual, false, !manual, true, false, webSearch, metered,
			local, subscription, metered, false, false, List.of());
	}
}
