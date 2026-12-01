package com.shiftwork.tools;

import com.shiftwork.domain.ChatModels.ToolCallTraceSummary;
import com.shiftwork.domain.ToolCapabilityFlag;
import com.shiftwork.security.CapabilityTokenService;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.tool.gmail.GmailToolAdapter;
import java.net.http.HttpClient;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Enforces capability-token verification and OAuth token resolution before delegating
 * read-only Gmail queries to {@link GmailToolAdapter}.
 */
@Service
public class GmailReadService {

	private final GoogleGmailOAuthService oauth;
	private final CapabilityTokenService capabilityTokens;
	private final GmailToolAdapter adapter;

	public record GmailMessageExcerpt(
		String id,
		String subject,
		String from,
		String date,
		String snippet,
		String bodyExcerpt
	) {}

	public record GmailSearchResult(
		String accountLabel,
		List<GmailMessageExcerpt> messages,
		ToolCallTraceSummary traceSummary
	) {}

	@Autowired
	public GmailReadService(GoogleGmailProperties properties, GoogleGmailOAuthService oauth,
		CapabilityTokenService capabilityTokens, OutputRedactor redactor, JsonMapper json) {
		this(oauth, capabilityTokens, new GmailToolAdapter(properties.apiBaseUrl(), json, null, redactor::redact));
	}

	GmailReadService(GoogleGmailProperties properties, GoogleGmailOAuthService oauth,
		CapabilityTokenService capabilityTokens, OutputRedactor redactor, JsonMapper json, HttpClient http) {
		this(oauth, capabilityTokens, new GmailToolAdapter(properties.apiBaseUrl(), json, http, redactor::redact));
	}

	GmailReadService(GoogleGmailOAuthService oauth, CapabilityTokenService capabilityTokens, GmailToolAdapter adapter) {
		this.oauth = oauth;
		this.capabilityTokens = capabilityTokens;
		this.adapter = adapter;
	}

	public GmailSearchResult searchRecent(String capabilityToken, UUID toolConnectionId,
		UUID expectedOwnerUserId, UUID expectedCompanyId, UUID expectedAgentId,
		String query, int maxResults) {
		var verified = capabilityTokens.verify(capabilityToken, ToolCapabilityFlag.GMAIL_READ_METADATA,
			toolConnectionId, expectedOwnerUserId, expectedCompanyId, expectedAgentId);
		String accessToken = oauth.resolveValidAccessToken(toolConnectionId, expectedOwnerUserId);
		var output = adapter.searchRecent(accessToken, verified.accountLabel(), verified.capabilityMask(), query, maxResults);
		List<GmailMessageExcerpt> mapped = output.messages().stream()
			.map(m -> new GmailMessageExcerpt(m.id(), m.subject(), m.from(), m.date(), m.snippet(), m.bodyExcerpt()))
			.toList();
		return new GmailSearchResult(output.accountLabel(), mapped, output.traceSummary());
	}
}
