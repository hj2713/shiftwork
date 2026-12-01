package com.shiftwork.common.process;

import com.shiftwork.common.util.TextUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ephemeral per-run {@code 0o700} filesystem and environment sandbox for subprocess execution.
 * Scrubs all inherited ambient provider credentials and host secrets before spawning.
 */
public final class CredentialSandbox implements AutoCloseable {

	private static final List<String> SAFE_INHERITED_ENV_KEYS = List.of(
		"PATH", "LANG", "LC_ALL", "TERM", "TZ",
		"SYSTEMROOT", "SystemRoot", "PATHEXT"
	);

	public static final Set<String> SCRUBBED_CREDENTIAL_ENV_KEYS = Set.of(
		"OPENAI_API_KEY", "CODEX_API_KEY", "ANTHROPIC_API_KEY",
		"GEMINI_API_KEY", "GOOGLE_API_KEY", "GOOGLE_APPLICATION_CREDENTIALS",
		"CLAUDE_CODE_OAUTH_TOKEN", "GH_TOKEN", "GITHUB_TOKEN",
		"AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN",
		"SHIFTWORK_VAULT_KEY", "SHIFTWORK_CAPABILITY_SIGNING_KEY",
		"SPRING_DATASOURCE_PASSWORD", "SUPERMEMORY_API_KEY"
	);

	public record SandboxLayout(
		Path root,
		Path homeDir,
		Path xdgConfigHome,
		Path xdgDataHome,
		Path xdgCacheHome,
		Path tmpDir,
		Path workDir,
		Path providerHomeDir
	) {}

	private final SandboxLayout layout;

	private CredentialSandbox(SandboxLayout layout) {
		this.layout = layout;
	}

	public static CredentialSandbox create(String prefix) {
		String safePrefix = TextUtils.defaultIfBlank(prefix, "shiftwork-sandbox-");
		try {
			Path root = Files.createTempDirectory(safePrefix);
			ProcessUtils.setOwnerOnlyPermissions(root, true);
			Path home = createOwnerOnlyDir(root.resolve("home"));
			Path xdgConfig = createOwnerOnlyDir(root.resolve("xdg-config"));
			Path xdgData = createOwnerOnlyDir(root.resolve("xdg-data"));
			Path xdgCache = createOwnerOnlyDir(root.resolve("xdg-cache"));
			Path tmp = createOwnerOnlyDir(root.resolve("tmp"));
			Path work = createOwnerOnlyDir(root.resolve("work"));
			Path providerHome = createOwnerOnlyDir(root.resolve("provider-home"));
			return new CredentialSandbox(new SandboxLayout(
				root, home, xdgConfig, xdgData, xdgCache, tmp, work, providerHome
			));
		} catch (IOException ex) {
			throw new UncheckedIOException("Failed to create ephemeral credential sandbox", ex);
		}
	}

	public SandboxLayout layout() {
		return layout;
	}

	public Path homeDir() {
		return layout.homeDir();
	}

	public Path providerHomeDir() {
		return layout.providerHomeDir();
	}

	public Path workDir() {
		return layout.workDir();
	}

	/**
	 * Copies only authorized files/directories from {@code sourceDir} into {@code targetDir}
	 * with owner-only permissions ({@code 0o700} dirs, {@code 0o600} files).
	 */
	public static void copyAuthorizedState(Path sourceDir, Path targetDir) throws IOException {
		if (sourceDir == null || !Files.isDirectory(sourceDir)) {
			return;
		}
		createOwnerOnlyDir(targetDir);
		try (var stream = Files.walk(sourceDir)) {
			for (Path source : stream.toList()) {
				Path rel = sourceDir.relativize(source);
				if (rel.toString().isEmpty()) continue;
				Path dest = targetDir.resolve(rel.toString()).normalize();
				if (!dest.startsWith(targetDir)) {
					throw new IOException("Refusing path traversal while staging sandbox credentials");
				}
				if (Files.isSymbolicLink(source)) {
					continue;
				}
				if (Files.isDirectory(source)) {
					createOwnerOnlyDir(dest);
				} else if (Files.isRegularFile(source)) {
					createOwnerOnlyDir(dest.getParent());
					Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
					ProcessUtils.setOwnerOnlyPermissions(dest, false);
				}
			}
		}
	}

	/**
	 * Scrubs all inherited environment variables, retaining only allowlisted non-secret OS keys,
	 * applies isolated {@code 0o700} home/XDG/tmp variables, and injects only explicitly authorized overrides.
	 */
	public static void applyIsolatedEnvironment(
		Map<String, String> env,
		SandboxLayout layout,
		Map<String, String> authorizedOverrides
	) {
		if (env == null || layout == null) return;
		Map<String, String> preserved = extractSafeBaseEnv(env);
		env.clear();
		env.putAll(preserved);
		ProcessUtils.prependStandardPath(env);
		env.put("HOME", layout.homeDir().toAbsolutePath().toString());
		env.put("USERPROFILE", layout.homeDir().toAbsolutePath().toString());
		env.put("XDG_CONFIG_HOME", layout.xdgConfigHome().toAbsolutePath().toString());
		env.put("XDG_DATA_HOME", layout.xdgDataHome().toAbsolutePath().toString());
		env.put("XDG_CACHE_HOME", layout.xdgCacheHome().toAbsolutePath().toString());
		env.put("TMPDIR", layout.tmpDir().toAbsolutePath().toString());
		env.put("TEMP", layout.tmpDir().toAbsolutePath().toString());
		env.put("TMP", layout.tmpDir().toAbsolutePath().toString());
		env.put("BROWSER", "true");
		if (authorizedOverrides != null) {
			for (var entry : authorizedOverrides.entrySet()) {
				if (!TextUtils.isBlank(entry.getKey()) && entry.getValue() != null) {
					env.put(entry.getKey(), entry.getValue());
				}
			}
		}
	}

	/**
	 * Scrubs all inherited ambient secrets for interactive login or status checks while binding
	 * {@code HOME} / {@code XDG_*} to the target connection/attempt directory.
	 */
	public static void applyDirectoryEnvironment(
		Map<String, String> env,
		Path isolatedHomeDir,
		Map<String, String> authorizedOverrides
	) {
		if (env == null || isolatedHomeDir == null) return;
		try {
			Path absHome = isolatedHomeDir.toAbsolutePath().normalize();
			Path xdgConfig = createOwnerOnlyDir(absHome.resolve(".config"));
			Path xdgData = createOwnerOnlyDir(absHome.resolve(".local/share"));
			Path xdgCache = createOwnerOnlyDir(absHome.resolve(".cache"));
			Map<String, String> preserved = extractSafeBaseEnv(env);
			env.clear();
			env.putAll(preserved);
			ProcessUtils.prependStandardPath(env);
			env.put("HOME", absHome.toString());
			env.put("USERPROFILE", absHome.toString());
			env.put("XDG_CONFIG_HOME", xdgConfig.toString());
			env.put("XDG_DATA_HOME", xdgData.toString());
			env.put("XDG_CACHE_HOME", xdgCache.toString());
			env.put("BROWSER", "true");
			if (authorizedOverrides != null) {
				for (var entry : authorizedOverrides.entrySet()) {
					if (!TextUtils.isBlank(entry.getKey()) && entry.getValue() != null) {
						env.put(entry.getKey(), entry.getValue());
					}
				}
			}
		} catch (IOException ex) {
			throw new UncheckedIOException("Failed to prepare isolated directory environment", ex);
		}
	}

	/**
	 * Sanitizes a {@link ProcessBuilder} environment for internal Shiftwork {@code git} commands.
	 */
	public static void sanitizeGitEnvironment(Map<String, String> env, Path isolatedHome) {
		if (env == null) return;
		Map<String, String> preserved = extractSafeBaseEnv(env);
		env.clear();
		env.putAll(preserved);
		ProcessUtils.prependStandardPath(env);
		if (isolatedHome != null) {
			String homeStr = isolatedHome.toAbsolutePath().normalize().toString();
			env.put("HOME", homeStr);
			env.put("XDG_CONFIG_HOME", homeStr);
		}
		env.put("GIT_TERMINAL_PROMPT", "0");
		env.put("GIT_CONFIG_NOSYSTEM", "1");
		env.put("GIT_CONFIG_GLOBAL", "/dev/null");
		env.put("GIT_AUTHOR_NAME", "Shiftwork");
		env.put("GIT_AUTHOR_EMAIL", "workspace@shiftwork.local");
		env.put("GIT_COMMITTER_NAME", "Shiftwork");
		env.put("GIT_COMMITTER_EMAIL", "workspace@shiftwork.local");
	}

	private static Map<String, String> extractSafeBaseEnv(Map<String, String> env) {
		Map<String, String> preserved = new LinkedHashMap<>();
		for (String key : SAFE_INHERITED_ENV_KEYS) {
			String val = env.get(key);
			if (val != null) {
				preserved.put(key, val);
			}
		}
		return preserved;
	}

	private static Path createOwnerOnlyDir(Path dir) throws IOException {
		Files.createDirectories(dir);
		ProcessUtils.setOwnerOnlyPermissions(dir, true);
		return dir;
	}

	@Override
	public void close() {
		ProcessUtils.deleteRecursively(layout.root());
	}
}
