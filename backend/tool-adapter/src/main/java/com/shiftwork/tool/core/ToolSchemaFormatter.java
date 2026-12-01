package com.shiftwork.tool.core;

import com.shiftwork.common.util.NullSafe;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Converts a model-agnostic {@link ToolAdapter} definition into the native tool declaration
 * expected by OpenAI, Anthropic Claude, Google Gemini, or plain-text prompt context.
 */
public final class ToolSchemaFormatter {

	private ToolSchemaFormatter() {}

	public static Map<String, Object> format(ToolAdapter tool, ToolModelDialect dialect) {
		NullSafe.requireNonNull(tool, "tool");
		ToolModelDialect target = dialect == null ? ToolModelDialect.PROMPT_CONTEXT : dialect;
		Map<String, Object> jsonSchema = buildJsonSchema(tool.parameters());

		return switch (target) {
			case OPENAI_RESPONSES -> Map.of(
				"type", "function",
				"name", tool.toolName(),
				"description", tool.description(),
				"parameters", jsonSchema
			);
			case ANTHROPIC_MESSAGES -> Map.of(
				"name", tool.toolName(),
				"description", tool.description(),
				"input_schema", jsonSchema
			);
			case GEMINI_DECLARATION -> Map.of(
				"name", tool.toolName(),
				"description", tool.description(),
				"parameters", jsonSchema
			);
			case PROMPT_CONTEXT -> Map.of(
				"tool", tool.toolName(),
				"description", tool.description(),
				"parameters", jsonSchema
			);
		};
	}

	private static Map<String, Object> buildJsonSchema(List<ToolAdapter.ToolParameter> params) {
		Map<String, Object> properties = new LinkedHashMap<>();
		List<String> required = new ArrayList<>();
		for (ToolAdapter.ToolParameter param : NullSafe.orEmpty(params)) {
			properties.put(param.name(), Map.of(
				"type", param.type(),
				"description", param.description()
			));
			if (param.required()) required.add(param.name());
		}
		Map<String, Object> schema = new LinkedHashMap<>();
		schema.put("type", "object");
		schema.put("properties", properties);
		if (!required.isEmpty()) schema.put("required", List.copyOf(required));
		return schema;
	}
}
