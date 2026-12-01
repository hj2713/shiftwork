package com.shiftwork.connection;

import com.shiftwork.security.SecretVaultService;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public class ChatGptAuthProperties {
	private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
	private static final Set<String> NON_LOCAL_DEPLOY_MODES = Set.of("prod", "production", "staging", "cloud");

	private final boolean nonLocalProfile;
	private final String deploymentMode;
	private final boolean localChatGptEnabled;
	private final boolean localCliEnabled;
	private final String storageDir;
	private final String webOrigin;
	private final String clientId;
	private final String clientSecret;
	private final String authorizeUrl;
	private final String tokenUrl;
	private final String redirectUri;
	private final String responsesUrl;
	private final String modelsUrl;
	private final SecretVaultService vault;

	@Autowired
	public ChatGptAuthProperties(
		Environment env,
		SecretVaultService vault,
		@Value("${shiftwork.deployment-mode:local}") String deploymentMode,
		@Value("${shiftwork.local-chatgpt.enabled:true}") boolean localChatGptEnabled,
		@Value("${shiftwork.local-cli.enabled:true}") boolean localCliEnabled,
		@Value("${shiftwork.storage-dir:./data/storage}") String storageDir,
		@Value("${shiftwork.web-origin:}") String webOrigin,
		@Value("${shiftwork.openai-siwc.client-id:}") String clientId,
		@Value("${shiftwork.openai-siwc.client-secret:}") String clientSecret,
		@Value("${shiftwork.openai-siwc.authorize-url:https://auth.openai.com/api/accounts/authorize}") String authorizeUrl,
		@Value("${shiftwork.openai-siwc.token-url:https://auth.openai.com/api/accounts/oauth/token}") String tokenUrl,
		@Value("${shiftwork.openai-siwc.redirect-uri:}") String redirectUri,
		@Value("${shiftwork.openai-siwc.responses-url:https://api.openai.com/v1/responses}") String responsesUrl,
		@Value("${shiftwork.openai-siwc.models-url:https://api.openai.com/v1/models}") String modelsUrl
	) {
		this.nonLocalProfile = env.acceptsProfiles(Profiles.of("prod", "production", "staging", "cloud"));
		this.deploymentMode = deploymentMode == null ? "local" : deploymentMode.strip().toLowerCase(Locale.ROOT);
		this.localChatGptEnabled = localChatGptEnabled;
		this.localCliEnabled = localCliEnabled;
		this.storageDir = storageDir;
		this.webOrigin = webOrigin == null ? "" : webOrigin.strip();
		this.clientId = clientId == null ? "" : clientId.strip();
		this.clientSecret = clientSecret == null ? "" : clientSecret.strip();
		this.authorizeUrl = authorizeUrl == null ? "" : authorizeUrl.strip();
		this.tokenUrl = tokenUrl == null ? "" : tokenUrl.strip();
		this.redirectUri = redirectUri == null ? "" : redirectUri.strip();
		this.responsesUrl = responsesUrl == null ? "" : responsesUrl.strip();
		this.modelsUrl = modelsUrl == null ? "" : modelsUrl.strip();
		this.vault = vault;
	}

	public ChatGptAuthProperties(
		Environment env,
		SecretVaultService vault,
		boolean localChatGptEnabled,
		boolean localCliEnabled,
		String storageDir,
		String webOrigin,
		String clientId,
		String clientSecret,
		String authorizeUrl,
		String tokenUrl,
		String redirectUri,
		String responsesUrl,
		String modelsUrl
	) {
		this(env, vault, "local", localChatGptEnabled, localCliEnabled, storageDir, webOrigin,
			clientId, clientSecret, authorizeUrl, tokenUrl, redirectUri, responsesUrl, modelsUrl);
	}

	/** Returns true only in local development environments (never in prod/production/staging/cloud or non-local origins). */
	public boolean isLocalDevEnvironment() {
		if (nonLocalProfile || NON_LOCAL_DEPLOY_MODES.contains(deploymentMode)) {
			return false;
		}
		if (!webOrigin.isBlank() && !isLoopbackOrigin(webOrigin)) {
			return false;
		}
		return !hasCloudContainerMarkers();
	}

	/** Local device-auth and plaintext local-host Codex file mode are strictly forbidden outside local dev. */
	public boolean isLocalChatGptAvailable() {
		return isLocalDevEnvironment() && localChatGptEnabled;
	}

	/** Local Claude/Antigravity CLI subscriptions are strictly local-only and disabled outside local dev. */
	public boolean isLocalCliAvailable() {
		return isLocalDevEnvironment() && localCliEnabled;
	}

	private static boolean isLoopbackOrigin(String origin) {
		try {
			URI uri = URI.create(origin);
			String host = uri.getHost();
			return host != null && LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT));
		} catch (RuntimeException ex) {
			return false;
		}
	}

	private static boolean hasCloudContainerMarkers() {
		return hasNonBlankEnv("KUBERNETES_SERVICE_HOST")
			|| hasNonBlankEnv("FLY_APP_NAME")
			|| hasNonBlankEnv("RENDER")
			|| hasNonBlankEnv("RAILWAY_ENVIRONMENT")
			|| hasNonBlankEnv("DYNO");
	}

	private static boolean hasNonBlankEnv(String key) {
		String val = System.getenv(key);
		return val != null && !val.isBlank();
	}

	public boolean isCloudSiwcConfigured() {
		return !clientId.isBlank() && vault.configured();
	}

	public boolean isCloudClientIdConfigured() {
		return !clientId.isBlank();
	}

	public String storageDir() { return storageDir; }
	public String webOrigin() { return webOrigin; }
	public String clientId() { return clientId; }
	public String clientSecret() { return clientSecret; }
	public String authorizeUrl() { return authorizeUrl; }
	public String tokenUrl() { return tokenUrl; }
	public String redirectUri() { return redirectUri; }
	public String responsesUrl() { return responsesUrl; }
	public String modelsUrl() { return modelsUrl; }
}
