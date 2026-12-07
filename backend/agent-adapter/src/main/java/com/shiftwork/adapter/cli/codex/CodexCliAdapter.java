package com.shiftwork.adapter.cli.codex;

import com.shiftwork.adapter.cli.AbstractCliAgentAdapter;
import com.shiftwork.adapter.cli.CliExecOutcome;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.adapter.cli.CliLoginListener;
import com.shiftwork.common.process.CredentialSandbox;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunnerProtocol;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Local OpenAI Codex CLI adapter ({@code codex login --device-auth}, {@code codex exec --sandbox read-only --json -}).
 */
public final class CodexCliAdapter extends AbstractCliAgentAdapter {

	private static final Pattern DEVICE_URL = Pattern.compile("https://auth\\.openai\\.com/[^\\s\\x00-\\x1f]+");
	private static final Pattern DEVICE_CODE = Pattern.compile("\\b([A-Z0-9]{4,5}-[A-Z0-9]{4,5})\\b");

	private final JsonMapper json;

	public CodexCliAdapter(JsonMapper json) {
		this.json = NullSafe.requireNonNull(json, "json");
	}

	@Override
	public CliKind cliKind() {
		return CliKind.CODEX;
	}

	@Override
	protected Map<String, String> providerEnvironmentOverrides(Path homeDir) {
		return Map.of("CODEX_HOME", homeDir.toAbsolutePath().toString());
	}

	@Override
	protected Map<String, String> stageExecutionSandbox(CredentialSandbox sandbox, Path connectionHomeDir) throws IOException {
		CredentialSandbox.copyAuthorizedState(connectionHomeDir, sandbox.providerHomeDir());
		return Map.of("CODEX_HOME", sandbox.providerHomeDir().toAbsolutePath().toString());
	}

	@Override
	protected List<String> buildLoginCommand(String pythonBinary, String cliBinary) {
		return List.of(pythonBinary, "-u", "-c", ProcessUtils.PTY_BRIDGE_SCRIPT, cliBinary, "login", "--device-auth");
	}

	@Override
	protected void inspectLoginOutput(String cleanOutput, CliLoginListener listener, LoginParseState state) {
		if (state.capturedUrl == null) {
			Matcher urlMatcher = DEVICE_URL.matcher(cleanOutput);
			if (urlMatcher.find()) state.capturedUrl = urlMatcher.group();
		}
		if (state.capturedCode == null) {
			Matcher codeMatcher = DEVICE_CODE.matcher(cleanOutput);
			if (codeMatcher.find()) state.capturedCode = codeMatcher.group(1);
		}
		if (state.capturedUrl != null && state.capturedCode != null) {
			state.promptSent = true;
			listener.onDeviceVerificationPrompt(state.capturedUrl, state.capturedCode);
		}
	}

	@Override
	protected boolean verifyLoginCompleted(int exitCode, Path homeDir) {
		return exitCode == 0 && Files.isRegularFile(homeDir.resolve("auth.json"));
	}

	@Override
	public boolean isSignedIn(Path homeDir) {
		if (homeDir == null || !Files.isRegularFile(homeDir.resolve("auth.json"))) return false;
		String codex = ProcessUtils.resolveBinary(cliKind().binaryName());
		if (codex == null) return false;
		ProcessBuilder pb = new ProcessBuilder(codex, "login", "status");
		pb.redirectErrorStream(true);
		applyLoginEnvironment(pb.environment(), homeDir);
		try {
			Process process = pb.start();
			String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			if (!process.waitFor(5, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return false;
			}
			return process.exitValue() == 0 && out.toLowerCase().contains("logged in using chatgpt");
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		} catch (IOException ex) {
			return false;
		}
	}

	@Override
	protected List<String> buildExecuteCommand(String cliBinary, RunnerProtocol.RunPayload payload, int timeoutSec) {
		String sandboxMode = (payload != null && payload.acp() != null && !payload.acp().allowWorkspaceWrite())
			? "read-only"
			: "workspace-write";
		return List.of(
			cliBinary, "exec", "--ignore-user-config", "--skip-git-repo-check", "--ephemeral",
			"--sandbox", sandboxMode, "--disable", "shell_tool", "--disable", "unified_exec",
			"--disable", "multi_agent", "-c", "web_search=\"disabled\"", "--json", "-"
		);
	}

	@Override
	protected String buildStdinPrompt(RunnerProtocol.RunPayload payload) {
		return TextUtils.joinNonBlank("\n\n", payload.compiledInstructions(), payload.title(), payload.promptBody());
	}

	@Override
	protected void onStdoutLine(String line, List<String> collected, Consumer<String> lineSink) {
		if (TextUtils.isBlank(line)) return;
		collected.add(line);
		if (lineSink == null) return;
		try {
			JsonNode event = json.readTree(line);
			if ("item.completed".equals(event.path("type").asString(""))
				&& "agent_message".equals(event.path("item").path("type").asString(""))) {
				String text = event.path("item").path("text").asString("");
				if (!text.isBlank()) {
					lineSink.accept(text.endsWith("\n") ? text : text + "\n");
				}
			}
		} catch (RuntimeException ignored) {
			// Ignore non-JSON diagnostic lines.
		}
	}

	@Override
	protected CliExecOutcome parseExecutionOutput(int exitCode, List<String> stdoutLines, String stderr,
		Consumer<String> lineSink) {
		if (exitCode != 0) {
			return CliExecOutcome.failed(classifyCliError(stderr),
				TextUtils.isBlank(stderr) ? "Local Codex did not finish."
					: extractSanitizedError(stderr, "ChatGPT sign-in did not complete."));
		}
		String latest = "";
		for (String line : stdoutLines) {
			try {
				JsonNode event = json.readTree(line);
				if ("item.completed".equals(event.path("type").asString(""))
					&& "agent_message".equals(event.path("item").path("type").asString(""))) {
					String text = event.path("item").path("text").asString("");
					if (!text.isBlank()) latest = text;
				}
			} catch (RuntimeException ignored) {
				// Ignore non-JSON lines.
			}
		}
		if (TextUtils.isBlank(latest)) {
			return CliExecOutcome.failed(RunFailureKind.UNKNOWN, "ChatGPT finished without a text response.");
		}
		return CliExecOutcome.ok(latest);
	}
}
