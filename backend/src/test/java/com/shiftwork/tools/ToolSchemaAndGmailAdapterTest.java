package com.shiftwork.tools;

import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.ToolCapabilityFlag;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.tool.core.ToolAdapterRegistry;
import com.shiftwork.tool.core.ToolModelDialect;
import com.shiftwork.tool.core.ToolSchemaFormatter;
import com.shiftwork.tool.gmail.GmailToolAdapter;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ToolSchemaAndGmailAdapterTest {

	@Test
	void adaptsToolSchemasAcrossOpenAiAnthropicGeminiAndPromptDialects() {
		GmailToolAdapter gmail = new GmailToolAdapter("https://gmail.googleapis.com", JsonMapper.builder().build(), null, s -> s);
		ToolAdapterRegistry registry = new ToolAdapterRegistry(List.of(gmail));
		assertTrue(registry.find(ToolKind.GMAIL_READONLY).isPresent());

		var openai = gmail.toModelSchema(ProviderKind.OPENAI);
		assertEquals("function", openai.get("type"));
		assertEquals("gmail_search_recent", openai.get("name"));

		var anthropic = gmail.toModelSchema(ProviderKind.ANTHROPIC);
		assertTrue(anthropic.containsKey("input_schema"));
		assertFalse(anthropic.containsKey("type"));

		var gemini = ToolSchemaFormatter.format(gmail, ToolModelDialect.GEMINI_DECLARATION);
		assertTrue(gemini.containsKey("parameters"));
	}

	@Test
	void gmailAdapterRespectsCapabilityMaskAndRedactsSecretsWithoutDb() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/gmail/v1/users/me/messages", exchange -> {
			try (exchange) {
				String path = exchange.getRequestURI().getPath();
				String body = path.endsWith("/msg-1")
					? "{\"id\":\"msg-1\",\"snippet\":\"Bearer secret-tok\",\"payload\":{\"headers\":[{\"name\":\"Subject\",\"value\":\"Invoice\"},{\"name\":\"From\",\"value\":\"billing@acme.test\"}]}}"
					: "{\"messages\":[{\"id\":\"msg-1\"}]}";
				byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			GmailToolAdapter gmail = new GmailToolAdapter(base, JsonMapper.builder().build(), null,
				text -> text.replace("secret-tok", "[REDACTED]"));
			assertTrue(gmail.shouldAutoInvokeForPrompt("Check my email inbox for invoices"));
			assertFalse(gmail.shouldAutoInvokeForPrompt("Write a haiku about clouds"));

			var out = gmail.searchRecent("oauth-access", "alice@gmail.com",
				ToolCapabilityFlag.GMAIL_READ_METADATA, "invoice", 5);
			assertEquals(1, out.messages().size());
			assertEquals("Invoice", out.messages().get(0).subject());
			assertNull(out.messages().get(0).bodyExcerpt());
			assertFalse(out.messages().get(0).snippet().contains("secret-tok"));
		} finally {
			server.stop(0);
		}
	}
}
