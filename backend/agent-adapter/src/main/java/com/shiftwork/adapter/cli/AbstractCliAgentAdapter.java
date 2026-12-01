package com.shiftwork.adapter.cli;

import com.shiftwork.common.process.CredentialSandbox;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.common.util.TimeUtils;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunnerProtocol;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Template base class for local CLI adapters, consolidating binary lookup, PTY login bridging,
 * virtual-thread timeout/cancellation watching, stderr capture, ANSI sanitization, and error mapping.
 */
public abstract class AbstractCliAgentAdapter implements CliAgentAdapter {

	@Override
	public boolean isCliAvailable() {
		return ProcessUtils.resolveBinary(cliKind().binaryName()) != null;
	}

	@Override
	public boolean isPythonAvailable() {
		return ProcessUtils.resolveBinary("python3") != null;
	}

	protected abstract Map<String, String> providerEnvironmentOverrides(Path homeDir);

	protected void applyLoginEnvironment(Map<String, String> env, Path homeDir) {
		CredentialSandbox.applyDirectoryEnvironment(env, homeDir, providerEnvironmentOverrides(homeDir));
	}

	protected Map<String, String> stageExecutionSandbox(CredentialSandbox sandbox, Path connectionHomeDir) throws IOException {
		CredentialSandbox.copyAuthorizedState(connectionHomeDir, sandbox.homeDir());
		return providerEnvironmentOverrides(sandbox.homeDir());
	}

	protected abstract List<String> buildLoginCommand(String pythonBinary, String cliBinary);

	protected abstract void inspectLoginOutput(String cleanOutput, CliLoginListener listener, LoginParseState state);

	protected abstract boolean verifyLoginCompleted(int exitCode, Path homeDir);

	protected abstract List<String> buildExecuteCommand(String cliBinary, RunnerProtocol.RunPayload payload, int timeoutSec);

	protected String buildStdinPrompt(RunnerProtocol.RunPayload payload) {
		return null;
	}

	protected CliExecOutcome parseExecutionOutput(
		int exitCode,
		List<String> stdoutLines,
		String stderr,
		Consumer<String> lineSink
	) {
		if (exitCode != 0) {
			RunFailureKind kind = classifyCliError(stderr);
			String fallback = "Local " + cliKind().displayName() + " did not finish.";
			return CliExecOutcome.failed(kind, extractSanitizedError(stderr, fallback));
		}
		String output = String.join("\n", stdoutLines).strip();
		if (output.isBlank()) {
			return CliExecOutcome.failed(RunFailureKind.UNKNOWN,
				cliKind().displayName() + " finished without a text response.");
		}
		return CliExecOutcome.ok(output);
	}

	protected void onStdoutLine(String line, List<String> collected, Consumer<String> lineSink) {
		collected.add(line);
		if (lineSink != null) lineSink.accept(line + "\n");
	}

	protected static final class LoginParseState {
		public boolean promptSent;
		public String capturedUrl;
		public String capturedCode;
	}

	@Override
	public CliLoginHandle startLogin(Path homeDir, CliLoginListener listener) {
		String binary = ProcessUtils.resolveBinary(cliKind().binaryName());
		String python = ProcessUtils.resolveBinary("python3");
		if (binary == null) {
			listener.onCompleted(false, cliKind().displayName() + " CLI was not found on this machine.");
			return CliLoginHandle.NOOP;
		}
		if (python == null) {
			listener.onCompleted(false, "Python 3 was not found on this machine.");
			return CliLoginHandle.NOOP;
		}
		ProcessBuilder pb = new ProcessBuilder(buildLoginCommand(python, binary));
		pb.redirectErrorStream(true);
		applyLoginEnvironment(pb.environment(), homeDir);
		try {
			Process process = pb.start();
			var stdinWriter = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
			Object stdinLock = new Object();
			LoginParseState state = new LoginParseState();
			Thread.ofVirtual().name(cliKind().storageFolder() + "-login").start(() -> {
				StringBuilder buffer = new StringBuilder();
				try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
					char[] chunk = new char[1024];
					int n;
					while ((n = reader.read(chunk)) != -1) {
						buffer.append(chunk, 0, n);
						if (!state.promptSent) {
							inspectLoginOutput(ProcessUtils.stripAnsi(buffer.toString()), listener, state);
						}
					}
					int exit = process.waitFor();
					if (verifyLoginCompleted(exit, homeDir)) {
						listener.onCompleted(true, null);
					} else {
						listener.onCompleted(false, extractSanitizedError(buffer.toString(),
							cliKind().displayName() + " sign-in did not complete."));
					}
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					process.destroyForcibly();
					listener.onCompleted(false, cliKind().displayName() + " sign-in was cancelled.");
				} catch (IOException ex) {
					process.destroyForcibly();
					listener.onCompleted(false, "Could not complete " + cliKind().displayName() + " sign-in.");
				}
			});
			return new CliLoginHandle() {
				@Override
				public void submitCode(String codeOrUrl) {
					if (TextUtils.isBlank(codeOrUrl)) return;
					String sanitized = codeOrUrl.replace("\r", "").replace("\n", "").strip();
					synchronized (stdinLock) {
						try {
							stdinWriter.write(sanitized);
							stdinWriter.newLine();
							stdinWriter.flush();
						} catch (IOException ignored) {}
					}
				}

				@Override
				public void cancel() {
					synchronized (stdinLock) {
						try {
							stdinWriter.close();
						} catch (IOException ignored) {}
					}
					terminateGracefully(process);
				}
			};
		} catch (IOException ex) {
			listener.onCompleted(false, "Could not launch " + cliKind().displayName() + " sign-in on this machine.");
			return CliLoginHandle.NOOP;
		}
	}

	@Override
	public CliExecOutcome execute(Path homeDir, RunnerProtocol.RunPayload payload,
		BooleanSupplier cancelRequested, Consumer<String> lineSink) {
		return execute(homeDir, null, payload, cancelRequested, lineSink);
	}

	@Override
	public CliExecOutcome execute(Path homeDir, Path workingDirectory, RunnerProtocol.RunPayload payload,
		BooleanSupplier cancelRequested, Consumer<String> lineSink) {
		String binary = ProcessUtils.resolveBinary(cliKind().binaryName());
		if (binary == null) {
			return CliExecOutcome.failed(RunFailureKind.CAPABILITY_UNSUPPORTED,
				cliKind().displayName() + " CLI is not available on this machine.");
		}
		if (!isSignedIn(homeDir)) {
			return CliExecOutcome.failed(RunFailureKind.AUTH_EXPIRED, cliKind().expiredMessage());
		}
		int timeoutSec = TimeUtils.clampTimeoutSeconds(payload.timeoutSec(), 300, 3600);
		CliExecOutcome preflightError = validateBeforeLaunch(payload, timeoutSec);
		if (preflightError != null) return preflightError;

		List<String> cmd = buildExecuteCommand(binary, payload, timeoutSec);
		String stdinPrompt = buildStdinPrompt(payload);
		Process process = null;
		try (CredentialSandbox sandbox = CredentialSandbox.create("shiftwork-" + cliKind().pathKey() + "-run-")) {
			Map<String, String> providerOverrides = stageExecutionSandbox(sandbox, homeDir);
			Path workDir = workingDirectory != null ? workingDirectory : sandbox.workDir();
			ProcessBuilder pb = new ProcessBuilder(cmd);
			pb.directory(workDir.toFile());
			pb.redirectErrorStream(false);
			CredentialSandbox.applyIsolatedEnvironment(pb.environment(), sandbox.layout(), providerOverrides);
			process = pb.start();
			if (stdinPrompt != null) {
				try (var writer = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8)) {
					writer.write(stdinPrompt);
				}
			} else {
				process.getOutputStream().close();
			}

			long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec);
			Process proc = process;
			Thread watcher = Thread.ofVirtual().name(cliKind().storageFolder() + "-cancel-watch").start(() -> {
				while (proc.isAlive()) {
					if ((cancelRequested != null && cancelRequested.getAsBoolean()) || System.nanoTime() > deadlineNs) {
						terminateGracefully(proc);
						break;
					}
					try {
						Thread.sleep(250);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
						break;
					}
				}
			});

			StringBuilder stderrBuf = new StringBuilder();
			Thread stderrReader = Thread.ofVirtual().name(cliKind().storageFolder() + "-stderr").start(() -> {
				try (var reader = new BufferedReader(new InputStreamReader(proc.getErrorStream(), StandardCharsets.UTF_8))) {
					String line;
					while ((line = reader.readLine()) != null) {
						if (!stderrBuf.isEmpty()) stderrBuf.append('\n');
						stderrBuf.append(line);
					}
				} catch (IOException ignored) {}
			});

			List<String> stdoutLines = new java.util.ArrayList<>();
			try (var stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = stdout.readLine()) != null) {
					onStdoutLine(line, stdoutLines, lineSink);
				}
			}

			int exit = process.waitFor();
			watcher.interrupt();
			stderrReader.join(2000);
			if (cancelRequested != null && cancelRequested.getAsBoolean()) {
				return CliExecOutcome.cancelled("Run cancelled.");
			}
			if (System.nanoTime() > deadlineNs) {
				return CliExecOutcome.timedOut("The local " + cliKind().displayName() + " run exceeded its time limit.");
			}
			return parseExecutionOutput(exit, stdoutLines, stderrBuf.toString().trim(), lineSink);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			if (process != null) process.destroyForcibly();
			return CliExecOutcome.cancelled("Run cancelled.");
		} catch (IOException ex) {
			if (process != null) process.destroyForcibly();
			if (cancelRequested != null && cancelRequested.getAsBoolean()) {
				return CliExecOutcome.cancelled("Run cancelled.");
			}
			return CliExecOutcome.failed(RunFailureKind.UNKNOWN,
				"Could not start the local " + cliKind().displayName() + " CLI.");
		}
	}

	protected CliExecOutcome validateBeforeLaunch(RunnerProtocol.RunPayload payload, int timeoutSec) {
		return null;
	}

	protected static boolean isCustomModelForNonOpenAiCli(String model) {
		if (TextUtils.isBlank(model)) return false;
		String clean = model.strip().toLowerCase();
		return !clean.equals("gpt-5-codex")
			&& !clean.startsWith("gpt-")
			&& !clean.startsWith("o1")
			&& !clean.startsWith("o3")
			&& !clean.startsWith("o4");
	}

	public static String extractSanitizedError(String raw, String fallback) {
		if (TextUtils.isBlank(raw)) return fallback;
		String[] lines = ProcessUtils.stripAnsi(raw).split("\\R");
		for (int i = lines.length - 1; i >= 0; i--) {
			String line = lines[i].trim();
			if (line.isBlank()) continue;
			if (line.contains("http://") || line.contains("https://") || line.contains("code=") || line.contains("token")) {
				continue;
			}
			return TextUtils.truncate(line, 300);
		}
		return fallback;
	}

	public static RunFailureKind classifyCliError(String text) {
		String lower = TextUtils.stripToEmpty(text).toLowerCase();
		if (lower.contains("429") || lower.contains("rate limit") || lower.contains("quota")) {
			return RunFailureKind.RATE_LIMITED_WINDOW;
		}
		if (lower.contains("401") || lower.contains("unauthorized") || lower.contains("please sign in")
			|| lower.contains("authentication required") || lower.contains("not logged in") || lower.contains("login")) {
			return RunFailureKind.AUTH_EXPIRED;
		}
		if (lower.contains("context") || lower.contains("too long") || lower.contains("too large")) {
			return RunFailureKind.CONTEXT_TOO_LONG;
		}
		return RunFailureKind.UNKNOWN;
	}

	private static void terminateGracefully(Process process) {
		process.destroy();
		try {
			if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			process.destroyForcibly();
		}
	}
}
