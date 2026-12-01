package com.shiftwork.adapter.cli.claude;

import com.shiftwork.adapter.cli.AbstractCliAgentAdapter;
import com.shiftwork.adapter.cli.CliExecOutcome;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.adapter.cli.CliLoginListener;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunnerProtocol;
import com.shiftwork.domain.ThinkingEffort;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Local Claude Code CLI adapter ({@code claude auth login --claudeai}, {@code claude -p --output-format stream-json}).
 */
public final class ClaudeCliAdapter extends AbstractCliAgentAdapter {

	private static final Pattern AUTH_URL = Pattern.compile("https://claude\\.com/[^\\s\\x00-\\x1f]+");
	private final JsonMapper json;

	public ClaudeCliAdapter(JsonMapper json) {
		this.json = NullSafe.requireNonNull(json, "json");
	}

	@Override
	public CliKind cliKind() {
		return CliKind.CLAUDE;
	}

	@Override
	protected void applyEnvironment(Map<String, String> env, Path homeDir) {
		ProcessUtils.prependStandardPath(env);
		String absHome = homeDir.toAbsolutePath().toString();
		env.put("HOME", absHome);
		env.put("CLAUDE_CONFIG_DIR", absHome);
		env.put("BROWSER", "true");
		env.remove("ANTHROPIC_API_KEY");
		env.remove("CLAUDE_CODE_OAUTH_TOKEN");
	}

	@Override
	protected List<String> buildLoginCommand(String pythonBinary, String cliBinary) {
		return List.of(pythonBinary, "-u", "-c", ProcessUtils.PTY_BRIDGE_SCRIPT, cliBinary, "auth", "login", "--claudeai");
	}

	@Override
	protected void inspectLoginOutput(String cleanOutput, CliLoginListener listener, LoginParseState state) {
		Matcher matcher = AUTH_URL.matcher(cleanOutput);
		if (matcher.find()) {
			state.promptSent = true;
			listener.onAuthorizeUrl(matcher.group());
		}
	}

	@Override
	protected boolean verifyLoginCompleted(int exitCode, Path homeDir) {
		return exitCode == 0 && isSignedIn(homeDir);
	}

	@Override
	public boolean isSignedIn(Path homeDir) {
		if (homeDir == null || !Files.isDirectory(homeDir)) return false;
		String binary = ProcessUtils.resolveBinary(cliKind().binaryName());
		if (binary == null) return false;
		ProcessBuilder pb = new ProcessBuilder(binary, "auth", "status", "--json");
		pb.redirectErrorStream(true);
		applyEnvironment(pb.environment(), homeDir);
		try {
			Process process = pb.start();
			String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			if (!process.waitFor(8, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return false;
			}
			return process.exitValue() == 0 && json.readTree(out).path("loggedIn").asBoolean(false);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		} catch (RuntimeException | IOException ex) {
			return false;
		}
	}

	@Override
	protected List<String> buildExecuteCommand(String cliBinary, RunnerProtocol.RunPayload payload, int timeoutSec) {
		var cmd = new ArrayList<String>();
		cmd.add(cliBinary);
		cmd.add("-p");
		cmd.add("--output-format");
		cmd.add("stream-json");
		cmd.add("--verbose");
		cmd.add("--no-session-persistence");
		cmd.add("--permission-mode");
		cmd.add("dontAsk");
		cmd.add("--tools");
		cmd.add("");
		if (!TextUtils.isBlank(payload.compiledInstructions())) {
			cmd.add("--system-prompt");
			cmd.add(payload.compiledInstructions());
		}
		if (isCustomModelForNonOpenAiCli(payload.model())) {
			cmd.add("--model");
			cmd.add(payload.model().strip());
		}
		if (payload.thinkingEffort() != null && payload.thinkingEffort() != ThinkingEffort.AUTO) {
			cmd.add("--effort");
			cmd.add(payload.thinkingEffort().name().toLowerCase());
		}
		return cmd;
	}

	@Override
	protected String buildStdinPrompt(RunnerProtocol.RunPayload payload) {
		String prompt = TextUtils.joinNonBlank("\n\n", payload.title(), payload.promptBody());
		return prompt.isBlank() ? "Complete the assigned task." : prompt;
	}

	@Override
	protected void onStdoutLine(String line, List<String> collected, Consumer<String> lineSink) {
		if (TextUtils.isBlank(line)) return;
		collected.add(line);
		if (lineSink == null) return;
		try {
			JsonNode event = json.readTree(line);
			if ("assistant".equals(event.path("type").asString(""))) {
				for (JsonNode block : event.path("message").path("content")) {
					if ("text".equals(block.path("type").asString(""))) {
						String text = block.path("text").asString("");
						if (!text.isBlank()) {
							lineSink.accept(text.endsWith("\n") ? text : text + "\n");
						}
					}
				}
			}
		} catch (RuntimeException ignored) {
			// Non-JSON diagnostic lines are ignored during streaming.
		}
	}

	@Override
	protected CliExecOutcome parseExecutionOutput(int exitCode, List<String> stdoutLines, String stderr,
		Consumer<String> lineSink) {
		StringBuilder assistantText = new StringBuilder();
		String resultText = "";
		boolean errorResult = false;
		String errorText = "";
		for (String line : stdoutLines) {
			try {
				JsonNode event = json.readTree(line);
				String type = event.path("type").asString("");
				if ("assistant".equals(type)) {
					for (JsonNode block : event.path("message").path("content")) {
						if ("text".equals(block.path("type").asString(""))) {
							String text = block.path("text").asString("");
							if (!text.isBlank()) {
								if (!assistantText.isEmpty()) assistantText.append('\n');
								assistantText.append(text);
							}
						}
					}
				} else if ("result".equals(type)) {
					if (event.path("is_error").asBoolean(false)) {
						errorResult = true;
						errorText = event.path("result").asString("");
					} else if (!event.path("result").asString("").isBlank()) {
						resultText = event.path("result").asString("");
					}
				}
			} catch (RuntimeException ignored) {
				// Ignore diagnostic output.
			}
		}
		if (exitCode != 0 || errorResult) {
			String combined = TextUtils.isBlank(errorText) ? stderr : errorText + "\n" + stderr;
			return CliExecOutcome.failed(classifyCliError(combined),
				extractSanitizedError(combined, "Local Claude did not finish."));
		}
		String output = !assistantText.isEmpty() ? assistantText.toString() : resultText;
		if (TextUtils.isBlank(output)) {
			return CliExecOutcome.failed(RunFailureKind.UNKNOWN, "Claude finished without a text response.");
		}
		if (assistantText.isEmpty() && lineSink != null) {
			lineSink.accept(output.endsWith("\n") ? output : output + "\n");
		}
		return CliExecOutcome.ok(output);
	}
}
