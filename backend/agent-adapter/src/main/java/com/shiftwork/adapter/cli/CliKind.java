package com.shiftwork.adapter.cli;

import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ProviderKind;

/**
 * Supported local CLI tools that authenticate via user subscriptions.
 */
public enum CliKind {
	CODEX(
		"codex",
		"codex",
		"local-codex",
		ProviderKind.OPENAI,
		ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION,
		"Codex",
		"ChatGPT subscription",
		"Connected via Codex CLI on this device",
		"ChatGPT sign-in expired. Reconnect ChatGPT.",
		"ChatGPT"
	),
	CLAUDE(
		"claude",
		"claude",
		"local-claude",
		ProviderKind.ANTHROPIC,
		ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION,
		"Claude",
		"Claude subscription",
		"Connected via Claude Code on this device",
		"Claude sign-in expired. Reconnect Claude.",
		"Claude"
	),
	ANTIGRAVITY(
		"antigravity",
		"agy",
		"local-antigravity",
		ProviderKind.GEMINI,
		ConnectionAuthKind.LOCAL_ANTIGRAVITY_SUBSCRIPTION,
		"Antigravity",
		"Antigravity subscription",
		"Connected via Antigravity CLI on this device",
		"Antigravity sign-in expired. Reconnect Antigravity.",
		"Antigravity"
	);

	private final String pathKey;
	private final String binaryName;
	private final String storageFolder;
	private final ProviderKind provider;
	private final ConnectionAuthKind authKind;
	private final String displayName;
	private final String defaultLabel;
	private final String connectedMessage;
	private final String expiredMessage;
	private final String completionLabel;

	CliKind(String pathKey, String binaryName, String storageFolder, ProviderKind provider, ConnectionAuthKind authKind,
		String displayName, String defaultLabel, String connectedMessage, String expiredMessage, String completionLabel) {
		this.pathKey = pathKey;
		this.binaryName = binaryName;
		this.storageFolder = storageFolder;
		this.provider = provider;
		this.authKind = authKind;
		this.displayName = displayName;
		this.defaultLabel = defaultLabel;
		this.connectedMessage = connectedMessage;
		this.expiredMessage = expiredMessage;
		this.completionLabel = completionLabel;
	}

	public String pathKey() { return pathKey; }
	public String binaryName() { return binaryName; }
	public String storageFolder() { return storageFolder; }
	public ProviderKind provider() { return provider; }
	public ConnectionAuthKind authKind() { return authKind; }
	public String displayName() { return displayName; }
	public String defaultLabel() { return defaultLabel; }
	public String connectedMessage() { return connectedMessage; }
	public String expiredMessage() { return expiredMessage; }
	public String completionLabel() { return completionLabel; }

	public static CliKind fromPathKey(String key) {
		if (key == null) return null;
		for (CliKind kind : values()) {
			if (kind.pathKey.equalsIgnoreCase(key.strip())) return kind;
		}
		return null;
	}

	public static CliKind fromAuthKind(ConnectionAuthKind authKind) {
		if (authKind == null) return null;
		for (CliKind kind : values()) {
			if (kind.authKind == authKind) return kind;
		}
		return null;
	}
}
