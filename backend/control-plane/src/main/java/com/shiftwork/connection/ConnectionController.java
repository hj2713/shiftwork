package com.shiftwork.connection;

import com.shiftwork.adapter.api.ApiKeyAdapterDispatcher;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.adapter.oauth.openai.OpenAiSiwcOAuthAdapter;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ConnectionSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@RestController
class ConnectionController {
	private final ConnectionService connections;
	private final LocalCliSubscriptionService localCliSubscriptions;
	private final OpenAiSiwcOAuthService oauth;
	private final OpenAiSiwcOAuthAdapter siwcAdapter;
	private final ApiKeyAdapterDispatcher apiKeyAdapter;

	@Autowired
	ConnectionController(ConnectionService connections, LocalCliSubscriptionService localCliSubscriptions,
		OpenAiSiwcOAuthService oauth, ChatGptAuthProperties authProperties, JsonMapper json,
		@Value("${shiftwork.server-api-key.openai-base-url:https://api.openai.com}") String openaiBaseUrl,
		@Value("${shiftwork.server-api-key.anthropic-base-url:https://api.anthropic.com}") String anthropicBaseUrl,
		@Value("${shiftwork.server-api-key.gemini-base-url:https://generativelanguage.googleapis.com}") String geminiBaseUrl) {
		this.connections = connections;
		this.localCliSubscriptions = localCliSubscriptions;
		this.oauth = oauth;
		this.siwcAdapter = new OpenAiSiwcOAuthAdapter(authProperties.responsesUrl(), authProperties.modelsUrl(), json);
		this.apiKeyAdapter = new ApiKeyAdapterDispatcher(openaiBaseUrl, anthropicBaseUrl, geminiBaseUrl, json);
	}

	record Create(@NotBlank @Size(max=120) @Pattern(regexp="[^\\x00]*") String label, @NotNull ProviderKind provider,
		@NotNull ConnectionAuthKind authKind, ConnectionScope scope, UUID departmentId,
		@Size(max=16384) String secretValue, UUID runnerId, @Size(max=120) @Pattern(regexp="[^\\x00]*") String defaultModel,
		Boolean isDefault, @Size(max=500) String baseUrl) {
		@Override public String toString() { return "Create[provider=" + provider + "]"; }
	}
	record Update(@Size(max=120) @Pattern(regexp="[^\\x00]*") String label, @Size(max=16384) String secretValue,
		ConnectionHealth health, Boolean isDefault) {
		@Override public String toString() { return "Update[health=" + health + "]"; }
	}
	record CompleteLocalChatGpt(@Size(max=120) @Pattern(regexp="[^\\x00]*") String label, Boolean isDefault) {}
	record SubmitLocalAuthCode(@NotBlank @Size(max=2048) @Pattern(regexp="[^\\x00]*") String code) {}

	@GetMapping("/api/me/connections/capabilities")
	ConnectionService.Capabilities capabilities(@AuthenticationPrincipal AuthenticatedUser user) {
		return connections.capabilities();
	}

	@GetMapping({"/api/me/connections/engines", "/api/companies/{companyId}/runtime/engines"})
	List<com.shiftwork.domain.AcpModels.RuntimeEngineDescriptor> runtimeEngines(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId) {
		if (companyId != null) {
			connections.requireCompanyReadAccess(user, companyId);
		}
		return connections.runtimeEngines();
	}

	@PostMapping("/api/me/connections/local-chatgpt/start")
	LocalCliSubscriptionService.DeviceAttemptView startLocalChatGpt(@AuthenticationPrincipal AuthenticatedUser user) {
		return localCliSubscriptions.startCodexAttempt(user);
	}

	@GetMapping("/api/me/connections/local-chatgpt/attempts/{attemptId}")
	LocalCliSubscriptionService.DeviceAttemptView getLocalChatGptAttempt(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID attemptId) {
		return localCliSubscriptions.getCodexAttempt(user, attemptId);
	}

	@PostMapping("/api/me/connections/local-chatgpt/attempts/{attemptId}/complete")
	@ResponseStatus(HttpStatus.CREATED)
	ConnectionSummary completeLocalChatGptAttempt(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID attemptId, @Valid @RequestBody(required = false) CompleteLocalChatGpt input) {
		var body = input == null ? new CompleteLocalChatGpt(null, null) : input;
		return localCliSubscriptions.completeCodexAttempt(user, attemptId, body.label(), Boolean.TRUE.equals(body.isDefault()));
	}

	@DeleteMapping("/api/me/connections/local-chatgpt/attempts/{attemptId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void cancelLocalChatGptAttempt(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID attemptId) {
		localCliSubscriptions.cancelCodexAttempt(user, attemptId);
	}

	@PostMapping("/api/me/connections/local-subscriptions/{provider}/start")
	LocalCliSubscriptionService.AttemptView startLocalCliSubscription(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable String provider) {
		return localCliSubscriptions.startAttempt(user, requireCliKind(provider));
	}

	@PostMapping("/api/me/connections/local-subscriptions/{provider}/attempts/{attemptId}/code")
	LocalCliSubscriptionService.AttemptView submitLocalCliAuthCode(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable String provider, @PathVariable UUID attemptId, @Valid @RequestBody SubmitLocalAuthCode input) {
		return localCliSubscriptions.submitCode(user, requireCliKind(provider), attemptId, input.code());
	}

	@GetMapping("/api/me/connections/local-subscriptions/{provider}/attempts/{attemptId}")
	LocalCliSubscriptionService.AttemptView getLocalCliAttempt(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable String provider, @PathVariable UUID attemptId) {
		return localCliSubscriptions.getAttempt(user, requireCliKind(provider), attemptId);
	}

	@PostMapping("/api/me/connections/local-subscriptions/{provider}/attempts/{attemptId}/complete")
	@ResponseStatus(HttpStatus.CREATED)
	ConnectionSummary completeLocalCliAttempt(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable String provider, @PathVariable UUID attemptId,
		@Valid @RequestBody(required = false) CompleteLocalChatGpt input) {
		var body = input == null ? new CompleteLocalChatGpt(null, null) : input;
		return localCliSubscriptions.completeAttempt(user, requireCliKind(provider), attemptId, body.label(),
			Boolean.TRUE.equals(body.isDefault()));
	}

	@DeleteMapping("/api/me/connections/local-subscriptions/{provider}/attempts/{attemptId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void cancelLocalCliAttempt(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String provider,
		@PathVariable UUID attemptId) {
		localCliSubscriptions.cancelAttempt(user, requireCliKind(provider), attemptId);
	}

	private static CliKind requireCliKind(String provider) {
		CliKind kind = CliKind.fromPathKey(provider);
		if (kind == null || kind == CliKind.CODEX) throw ApiException.notFound();
		return kind;
	}

	@GetMapping({"/api/me/connections", "/api/companies/{companyId}/connections"})
	List<ConnectionSummary> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable(required=false) UUID companyId) {
		return connections.list(user, companyId);
	}

	@PostMapping({"/api/me/connections", "/api/companies/{companyId}/connections"})
	@ResponseStatus(HttpStatus.CREATED)
	ConnectionSummary create(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable(required=false) UUID companyId,
		@Valid @RequestBody Create input) { return connections.create(user, companyId, input); }

	@PatchMapping({"/api/connections/{id}", "/api/companies/{companyId}/connections/{id}"})
	ConnectionSummary update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id,
		@PathVariable(required=false) UUID companyId, @Valid @RequestBody Update input) {
		return connections.update(user, companyId, id, input);
	}

	@DeleteMapping("/api/me/connections/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void deletePersonal(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id) {
		connections.delete(user, null, id, true);
	}

	@DeleteMapping({"/api/connections/{id}", "/api/companies/{companyId}/connections/{id}"})
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id, @PathVariable(required=false) UUID companyId) {
		connections.delete(user, companyId, id, false);
	}

	@PostMapping("/api/me/connections/{id}/verify")
	ConnectionService.Verification verifyPersonal(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id) {
		return verifyConnection(user, null, id, true);
	}

	@PostMapping({"/api/connections/{id}/verify", "/api/companies/{companyId}/connections/{id}/verify"})
	ConnectionService.Verification verify(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id,
		@PathVariable(required=false) UUID companyId) {
		return verifyConnection(user, companyId, id, false);
	}

	private ConnectionService.Verification verifyConnection(AuthenticatedUser user, UUID companyId, UUID id, boolean personalOnly) {
		var current = connections.require(user, companyId, id, personalOnly);
		if (current.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH && oauth.isAvailable()) {
			if (current.health() == ConnectionHealth.DISABLED || current.health() == ConnectionHealth.RATE_LIMITED
				|| current.health() == ConnectionHealth.NEEDS_REAUTH) {
				return connections.verify(user, companyId, id, personalOnly);
			}
			String accessToken = oauth.resolveValidAccessToken(id);
			var cred = new ProviderConnectionResolver.ResolvedCredential(id, ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
				current.provider(), current.authKind(), current.scope(), BillingModel.SUBSCRIPTION_ALLOWANCE,
				current.ownerUserId(), null, null, accessToken, null, current.capabilities());
			var result = siwcAdapter.verifyConnection(cred, null);
			return connections.recordCloudVerification(user, companyId, id, personalOnly,
				result.health(), result.message(), result.availableModels(), result.latencyMs(), result.failureKind());
		}
		if (current.authKind() == ConnectionAuthKind.SERVER_API_KEY && connections.isServerApiKeyAvailable()) {
			if (current.health() == ConnectionHealth.DISABLED || current.health() == ConnectionHealth.RATE_LIMITED
				|| current.health() == ConnectionHealth.NEEDS_REAUTH) {
				return connections.verify(user, companyId, id, personalOnly);
			}
			String secret = connections.resolveServerApiKeySecret(id);
			var cred = new ProviderConnectionResolver.ResolvedCredential(id, ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
				current.provider(), current.authKind(), current.scope(), BillingModel.API_METERED,
				current.ownerUserId(), null, null, secret, null, current.capabilities());
			var result = apiKeyAdapter.verifyConnection(cred, null);
			return connections.recordCloudVerification(user, companyId, id, personalOnly,
				result.health(), result.message(), result.availableModels(), result.latencyMs(), result.failureKind());
		}
		return connections.verify(user, companyId, id, personalOnly);
	}
}
