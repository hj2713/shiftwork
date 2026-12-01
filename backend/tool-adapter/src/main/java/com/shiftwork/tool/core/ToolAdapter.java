package com.shiftwork.tool.core;

import com.shiftwork.domain.ChatModels.ToolCallTraceSummary;
import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.ToolKind;
import java.util.List;
import java.util.Map;

/**
 * Model-agnostic contract for Shiftwork external tool integrations (Gmail, Slack, Notion, etc.).
 * Each tool defines its schema/parameters once and adapts to any model dialect via {@link ToolSchemaFormatter}.
 */
public interface ToolAdapter {

	ToolKind toolKind();

	String toolName();

	String description();

	List<ToolParameter> parameters();

	boolean shouldAutoInvokeForPrompt(String promptText);

	ToolInvocationResult invoke(ToolInvocationRequest request);

	record ToolParameter(String name, String type, String description, boolean required) {}

	record ToolInvocationRequest(
		String accessToken,
		String accountLabel,
		long capabilityMask,
		String promptText,
		int maxResults,
		Map<String, Object> arguments
	) {}

	record ToolInvocationResult(
		String accountLabel,
		String promptContextMarkdown,
		ToolCallTraceSummary traceSummary
	) {}

	default Map<String, Object> toModelSchema(ProviderKind provider) {
		return ToolSchemaFormatter.format(this, switch (provider) {
			case OPENAI, CUSTOM_OPENAI_COMPATIBLE -> ToolModelDialect.OPENAI_RESPONSES;
			case ANTHROPIC -> ToolModelDialect.ANTHROPIC_MESSAGES;
			case GEMINI -> ToolModelDialect.GEMINI_DECLARATION;
			case MANUAL -> ToolModelDialect.PROMPT_CONTEXT;
		});
	}
}
