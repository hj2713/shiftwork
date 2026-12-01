package com.shiftwork.tool.gmail;

import com.shiftwork.common.util.HttpUtils;
import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.ChatModels.ToolCallTraceSummary;
import com.shiftwork.domain.ToolCapabilityFlag;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.tool.core.ToolAdapter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pure Gmail read-only {@link ToolAdapter} implementation handling Gmail REST fetches,
 * excerpt extraction, and model-friendly context formatting.
 */
public class GmailToolAdapter implements ToolAdapter {

	public record GmailMessageExcerpt(
		String id,
		String subject,
		String from,
		String date,
		String snippet,
		String bodyExcerpt
	) {}

	public record GmailSearchOutput(
		String accountLabel,
		List<GmailMessageExcerpt> messages,
		ToolCallTraceSummary traceSummary,
		String promptContextMarkdown
	) {}

	private final String apiBaseUrl;
	private final JsonMapper json;
	private final HttpClient http;
	private final UnaryOperator<String> redactor;

	public GmailToolAdapter(String apiBaseUrl, JsonMapper json, HttpClient http, UnaryOperator<String> redactor) {
		this.apiBaseUrl = HttpUtils.trimTrailingSlashes(apiBaseUrl, "https://gmail.googleapis.com");
		this.json = NullSafe.requireNonNull(json, "json");
		this.http = NullSafe.orGet(http, () -> HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(15))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build());
		this.redactor = redactor == null ? UnaryOperator.identity() : redactor;
	}

	@Override
	public ToolKind toolKind() {
		return ToolKind.GMAIL_READONLY;
	}

	@Override
	public String toolName() {
		return "gmail_search_recent";
	}

	@Override
	public String description() {
		return "Search recent read-only emails from the user's connected Gmail inbox.";
	}

	@Override
	public List<ToolParameter> parameters() {
		return List.of(
			new ToolParameter("query", "string", "Gmail search query string", false),
			new ToolParameter("maxResults", "integer", "Maximum number of messages to return (1-10)", false)
		);
	}

	@Override
	public boolean shouldAutoInvokeForPrompt(String promptText) {
		if (TextUtils.isBlank(promptText)) return false;
		String lower = promptText.toLowerCase(Locale.ROOT);
		return lower.contains("gmail") || lower.contains("email") || lower.contains("mail")
			|| lower.contains("inbox") || lower.contains("message");
	}

	@Override
	public ToolInvocationResult invoke(ToolInvocationRequest request) {
		String query = extractSearchQuery(request.promptText());
		GmailSearchOutput out = searchRecent(
			request.accessToken(),
			request.accountLabel(),
			request.capabilityMask(),
			query,
			request.maxResults()
		);
		return new ToolInvocationResult(out.accountLabel(), out.promptContextMarkdown(), out.traceSummary());
	}

	public GmailSearchOutput searchRecent(String accessToken, String accountLabel, long capabilityMask,
		String query, int maxResults) {
		boolean includeBody = ToolCapabilityFlag.hasCapability(capabilityMask, ToolCapabilityFlag.GMAIL_READ_BODY);
		int limit = Math.max(1, Math.min(maxResults <= 0 ? 5 : maxResults, 10));
		String q = TextUtils.stripToEmpty(query);
		try {
			String listUrl = apiBaseUrl + "/gmail/v1/users/me/messages?maxResults=" + limit
				+ (q.isEmpty() ? "" : "&q=" + HttpUtils.urlEncodeUtf8(q));
			JsonNode listJson = getJson(listUrl, accessToken);
			List<GmailMessageExcerpt> results = new ArrayList<>();
			for (JsonNode item : listJson.path("messages")) {
				if (results.size() >= limit) break;
				String msgId = item.path("id").asString("");
				if (msgId.isBlank()) continue;
				String msgUrl = apiBaseUrl + "/gmail/v1/users/me/messages/" + msgId
					+ (includeBody ? "?format=full" : "?format=metadata&metadataHeaders=Subject&metadataHeaders=From&metadataHeaders=Date");
				JsonNode msgJson = getJson(msgUrl, accessToken);
				results.add(toExcerpt(msgId, msgJson, includeBody));
			}
			String summary = results.size() + (results.size() == 1 ? " message matched" : " messages matched");
			var trace = new ToolCallTraceSummary(ToolKind.GMAIL_READONLY, "SEARCH", accountLabel, true, summary);
			return new GmailSearchOutput(accountLabel, List.copyOf(results), trace, formatContext(accountLabel, results));
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			var trace = new ToolCallTraceSummary(ToolKind.GMAIL_READONLY, "SEARCH", accountLabel, true, "Interrupted");
			return new GmailSearchOutput(accountLabel, List.of(), trace, "");
		} catch (IOException ex) {
			var trace = new ToolCallTraceSummary(ToolKind.GMAIL_READONLY, "SEARCH", accountLabel, true, "Gmail read error");
			return new GmailSearchOutput(accountLabel, List.of(), trace, "");
		}
	}

	private static String extractSearchQuery(String text) {
		if (text == null) return "";
		return text.replaceAll("@[A-Za-z0-9_-]+", "").strip();
	}

	private static String formatContext(String accountLabel, List<GmailMessageExcerpt> messages) {
		if (messages.isEmpty()) return "";
		StringBuilder sb = new StringBuilder("\n### Recent Gmail Messages (").append(accountLabel).append(")\n");
		for (GmailMessageExcerpt m : messages) {
			sb.append("- From: ").append(m.from())
				.append(" | Subject: ").append(m.subject())
				.append(" | Date: ").append(m.date())
				.append("\n  Snippet: ").append(m.snippet()).append("\n");
			if (!TextUtils.isBlank(m.bodyExcerpt())) {
				sb.append("  Body: ").append(m.bodyExcerpt()).append("\n");
			}
		}
		return sb.toString();
	}

	private JsonNode getJson(String url, String accessToken) throws IOException, InterruptedException {
		var req = HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofSeconds(15))
			.header("Authorization", "Bearer " + accessToken)
			.header("Accept", "application/json")
			.GET().build();
		var resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
			throw new IOException("Gmail API returned HTTP " + resp.statusCode());
		}
		return json.readTree(resp.body());
	}

	private GmailMessageExcerpt toExcerpt(String id, JsonNode msg, boolean includeBody) {
		JsonNode payload = msg.path("payload");
		String subject = "";
		String from = "";
		String date = "";
		for (JsonNode header : payload.path("headers")) {
			String name = header.path("name").asString("");
			String value = header.path("value").asString("");
			if ("Subject".equalsIgnoreCase(name)) subject = value;
			else if ("From".equalsIgnoreCase(name)) from = value;
			else if ("Date".equalsIgnoreCase(name)) date = value;
		}
		String snippet = redact(msg.path("snippet").asString(""));
		String body = includeBody ? redact(extractBody(payload)) : null;
		if (body != null && body.length() > 1500) {
			body = body.substring(0, 1500) + "...";
		}
		return new GmailMessageExcerpt(id, redact(subject), redact(from), redact(date), snippet, body);
	}

	private String redact(String value) {
		return value == null ? null : redactor.apply(value);
	}

	private static String extractBody(JsonNode payload) {
		String direct = decodeBase64Url(payload.path("body").path("data").asString(""));
		if (!direct.isBlank()) return direct;
		for (JsonNode part : payload.path("parts")) {
			if ("text/plain".equalsIgnoreCase(part.path("mimeType").asString(""))) {
				String text = decodeBase64Url(part.path("body").path("data").asString(""));
				if (!text.isBlank()) return text;
			}
		}
		return "";
	}

	private static String decodeBase64Url(String encoded) {
		if (TextUtils.isBlank(encoded)) return "";
		try {
			return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
		} catch (IllegalArgumentException ex) {
			return "";
		}
	}
}
