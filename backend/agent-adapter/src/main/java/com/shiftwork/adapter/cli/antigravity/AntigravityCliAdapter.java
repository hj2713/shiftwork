package com.shiftwork.adapter.cli.antigravity;

import com.shiftwork.adapter.cli.AbstractCliAgentAdapter;
import com.shiftwork.adapter.cli.CliExecOutcome;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.adapter.cli.CliLoginListener;
import com.shiftwork.common.process.ProcessUtils;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local Antigravity CLI adapter ({@code agy acp --login}, {@code agy --print=...}).
 */
public final class AntigravityCliAdapter extends AbstractCliAgentAdapter {

	private static final Pattern AUTH_URL = Pattern.compile("https://accounts\\.google\\.com/o/oauth2/auth[^\\s\\x00-\\x1f]+");
	private static final int MAX_CLI_ARG_BYTES = 180_000;

	@Override
	public CliKind cliKind() {
		return CliKind.ANTIGRAVITY;
	}

	@Override
	protected void applyEnvironment(Map<String, String> env, Path homeDir) {
		ProcessUtils.prependStandardPath(env);
		env.put("HOME", homeDir.toAbsolutePath().toString());
		env.put("BROWSER", "true");
		env.remove("GEMINI_API_KEY");
		env.remove("GOOGLE_API_KEY");
		env.remove("GOOGLE_APPLICATION_CREDENTIALS");
	}

	@Override
	protected List<String> buildLoginCommand(String pythonBinary, String cliBinary) {
		return List.of(pythonBinary, "-u", "-c", ProcessUtils.PTY_BRIDGE_SCRIPT, cliBinary, "acp", "--login");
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
		if (!Files.isDirectory(homeDir.resolve(".gemini/antigravity-cli"))) return false;
		String binary = ProcessUtils.resolveBinary(cliKind().binaryName());
		if (binary == null) return false;
		ProcessBuilder pb = new ProcessBuilder(binary, "models");
		pb.redirectErrorStream(true);
		applyEnvironment(pb.environment(), homeDir);
		try {
			Process process = pb.start();
			if (!process.waitFor(10, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return false;
			}
			return process.exitValue() == 0;
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		} catch (IOException ex) {
			return false;
		}
	}

	@Override
	protected CliExecOutcome validateBeforeLaunch(RunnerProtocol.RunPayload payload, int timeoutSec) {
		String fullPrompt = fullPrompt(payload);
		if (fullPrompt.getBytes(StandardCharsets.UTF_8).length > MAX_CLI_ARG_BYTES) {
			return CliExecOutcome.failed(RunFailureKind.CONTEXT_TOO_LONG,
				"Prompt is too large for local Antigravity CLI invocation.");
		}
		return null;
	}

	@Override
	protected List<String> buildExecuteCommand(String cliBinary, RunnerProtocol.RunPayload payload, int timeoutSec) {
		var cmd = new ArrayList<String>();
		cmd.add(cliBinary);
		cmd.add("--output-format");
		cmd.add("text");
		cmd.add("--mode");
		cmd.add("plan");
		cmd.add("--sandbox");
		cmd.add("--disable-slash-commands");
		cmd.add("--print-timeout");
		cmd.add(timeoutSec + "s");
		if (isCustomModelForNonOpenAiCli(payload.model())) {
			cmd.add("--model");
			cmd.add(payload.model().strip());
		}
		if (payload.thinkingEffort() != null && payload.thinkingEffort() != ThinkingEffort.AUTO) {
			cmd.add("--effort");
			cmd.add(payload.thinkingEffort().name().toLowerCase());
		}
		cmd.add("--print=" + fullPrompt(payload));
		return cmd;
	}

	private static String fullPrompt(RunnerProtocol.RunPayload payload) {
		String prompt = TextUtils.joinNonBlank("\n\n", payload.compiledInstructions(), payload.title(), payload.promptBody());
		return prompt.isBlank() ? "Complete the assigned task." : prompt;
	}
}
