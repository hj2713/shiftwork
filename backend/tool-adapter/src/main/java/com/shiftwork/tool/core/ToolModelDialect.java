package com.shiftwork.tool.core;

/**
 * Target model/provider schema dialect used when adapting a Shiftwork tool definition
 * for different LLM APIs or prompt-based tool injection.
 */
public enum ToolModelDialect {
	OPENAI_RESPONSES,
	ANTHROPIC_MESSAGES,
	GEMINI_DECLARATION,
	PROMPT_CONTEXT
}
