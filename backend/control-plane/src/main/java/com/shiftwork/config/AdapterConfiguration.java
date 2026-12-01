package com.shiftwork.config;

import com.shiftwork.adapter.acp.AcpHostAdapter;
import com.shiftwork.adapter.api.ApiKeyAdapterDispatcher;
import com.shiftwork.adapter.cli.CliAdapterRegistry;
import com.shiftwork.adapter.cli.CliAgentAdapter;
import com.shiftwork.adapter.cli.antigravity.AntigravityCliAdapter;
import com.shiftwork.adapter.cli.claude.ClaudeCliAdapter;
import com.shiftwork.adapter.cli.codex.CodexCliAdapter;
import com.shiftwork.adapter.core.AdapterRegistry;
import com.shiftwork.adapter.oauth.openai.OpenAiSiwcOAuthAdapter;
import com.shiftwork.connection.ChatGptAuthProperties;
import com.shiftwork.document.core.DocumentHandlerRegistry;
import com.shiftwork.document.handlers.JsonDocumentHandler;
import com.shiftwork.document.handlers.MarkdownDocumentHandler;
import com.shiftwork.document.handlers.PlainTextDocumentHandler;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.tool.core.ToolAdapter;
import com.shiftwork.tool.core.ToolAdapterRegistry;
import com.shiftwork.tool.gmail.GmailToolAdapter;
import com.shiftwork.tools.GoogleGmailProperties;
import com.shiftwork.workspace.ExecutionWorkspaceManager;
import com.shiftwork.workspace.GitExecutionWorkspaceManager;
import java.nio.file.Path;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires modular adapter registries for AI models, local CLIs, external tools, and document handlers.
 */
@Configuration(proxyBeanMethods = false)
public class AdapterConfiguration {

	@Bean
	CliAgentAdapter codexCliAdapter(JsonMapper json) {
		return new CodexCliAdapter(json);
	}

	@Bean
	CliAgentAdapter claudeCliAdapter(JsonMapper json) {
		return new ClaudeCliAdapter(json);
	}

	@Bean
	CliAgentAdapter antigravityCliAdapter() {
		return new AntigravityCliAdapter();
	}

	@Bean
	CliAdapterRegistry cliAdapterRegistry(List<CliAgentAdapter> adapters) {
		return new CliAdapterRegistry(adapters);
	}

	@Bean
	ApiKeyAdapterDispatcher apiKeyAdapterDispatcher(
		JsonMapper json,
		@Value("${shiftwork.server-api-key.openai-base-url:https://api.openai.com}") String openaiBaseUrl,
		@Value("${shiftwork.server-api-key.anthropic-base-url:https://api.anthropic.com}") String anthropicBaseUrl,
		@Value("${shiftwork.server-api-key.gemini-base-url:https://generativelanguage.googleapis.com}") String geminiBaseUrl
	) {
		return new ApiKeyAdapterDispatcher(openaiBaseUrl, anthropicBaseUrl, geminiBaseUrl, json);
	}

	@Bean
	OpenAiSiwcOAuthAdapter openAiSiwcOAuthAdapter(ChatGptAuthProperties authProperties, JsonMapper json) {
		return new OpenAiSiwcOAuthAdapter(authProperties.responsesUrl(), authProperties.modelsUrl(), json);
	}

	@Bean
	AdapterRegistry agentAdapterRegistry(ApiKeyAdapterDispatcher apiKey, OpenAiSiwcOAuthAdapter siwc) {
		return new AdapterRegistry(List.of(siwc, apiKey));
	}

	@Bean
	AcpHostAdapter acpHostAdapter(
		JsonMapper json,
		@Value("${shiftwork.acp.command-override:}") String commandOverride
	) {
		List<String> override = (commandOverride == null || commandOverride.isBlank())
			? null
			: java.util.Arrays.stream(commandOverride.strip().split("\\s+")).toList();
		return new AcpHostAdapter(json, override);
	}

	@Bean
	GmailToolAdapter gmailToolAdapter(GoogleGmailProperties properties, OutputRedactor redactor, JsonMapper json) {
		return new GmailToolAdapter(properties.apiBaseUrl(), json, null, redactor::redact);
	}

	@Bean
	ToolAdapterRegistry toolAdapterRegistry(List<ToolAdapter> adapters) {
		return new ToolAdapterRegistry(adapters);
	}

	@Bean
	DocumentHandlerRegistry documentHandlerRegistry(JsonMapper json) {
		var markdown = new MarkdownDocumentHandler();
		return new DocumentHandlerRegistry(
			List.of(markdown, new PlainTextDocumentHandler(), new JsonDocumentHandler(json)),
			markdown
		);
	}

	@Bean
	ExecutionWorkspaceManager executionWorkspaceManager(ShiftworkProperties properties) {
		String configured = properties == null || properties.storageDir() == null || properties.storageDir().isBlank()
			? "./data/storage"
			: properties.storageDir().strip();
		return new GitExecutionWorkspaceManager(Path.of(configured));
	}
}
