package com.shiftwork.common.process;

import com.shiftwork.common.util.TextUtils;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Safe subprocess, binary resolution, and temporary filesystem helpers.
 */
public final class ProcessUtils {

	public static final Pattern ANSI_ESCAPE = Pattern.compile(
		"\\x1B(?:\\[[0-9;?]*[ -/]*[@-~]|\\][^\\x07\\x1B]*(?:\\x07|\\x1B\\\\))");

	public static final String PTY_BRIDGE_SCRIPT = """
		import os, pty, select, signal, subprocess, sys
		master, slave = pty.openpty()
		proc = subprocess.Popen(sys.argv[1:], stdin=slave, stdout=slave, stderr=slave, close_fds=True)
		os.close(slave)
		def forward(signum, frame):
		    if proc.poll() is None:
		        proc.terminate()
		signal.signal(signal.SIGTERM, forward)
		signal.signal(signal.SIGINT, forward)
		stdin_fd = sys.stdin.fileno()
		stdin_open = True
		try:
		    while True:
		        watch = [master] + ([stdin_fd] if stdin_open else [])
		        r, _, _ = select.select(watch, [], [], 0.2)
		        if stdin_fd in r:
		            data = os.read(stdin_fd, 4096)
		            if not data:
		                stdin_open = False
		            else:
		                os.write(master, data)
		        if master in r:
		            try:
		                data = os.read(master, 4096)
		            except OSError:
		                break
		            if not data:
		                break
		            sys.stdout.buffer.write(data)
		            sys.stdout.buffer.flush()
		        elif proc.poll() is not None:
		            break
		finally:
		    os.close(master)
		sys.exit(proc.wait())
		""";

	private ProcessUtils() {}

	public static String resolveBinary(String name) {
		if (TextUtils.isBlank(name)) return null;
		var dirs = new ArrayList<String>();
		String userHome = System.getProperty("user.home");
		if (!TextUtils.isBlank(userHome)) {
			dirs.add(Path.of(userHome, ".local", "bin").toString());
		}
		dirs.add("/opt/homebrew/bin");
		dirs.add("/usr/local/bin");
		String currentPath = System.getenv("PATH");
		if (!TextUtils.isBlank(currentPath)) {
			for (String dir : currentPath.split(Pattern.quote(File.pathSeparator))) {
				if (!dir.isBlank() && !isWrapperShimDir(dir)) dirs.add(dir);
			}
		}
		dirs.add("/usr/bin");
		dirs.add("/bin");
		for (String dir : dirs) {
			Path candidate = Path.of(dir, name);
			if (Files.isExecutable(candidate) && !Files.isDirectory(candidate)) {
				return candidate.toAbsolutePath().toString();
			}
		}
		return null;
	}

	private static boolean isWrapperShimDir(String dir) {
		return dir.contains("cmux-cli-shims") || dir.contains("cmux.app/");
	}

	public static void prependStandardPath(Map<String, String> env) {
		if (env == null) return;
		var parts = new ArrayList<String>();
		String userHome = System.getProperty("user.home");
		if (!TextUtils.isBlank(userHome)) {
			parts.add(Path.of(userHome, ".local", "bin").toString());
		}
		parts.add("/opt/homebrew/bin");
		parts.add("/usr/local/bin");
		String existing = env.getOrDefault("PATH", "");
		if (!existing.isBlank()) parts.add(existing);
		env.put("PATH", String.join(File.pathSeparator, parts));
	}

	public static String stripAnsi(String raw) {
		return raw == null ? "" : ANSI_ESCAPE.matcher(raw).replaceAll("");
	}

	public static void setOwnerOnlyPermissions(Path path, boolean directory) throws IOException {
		if (path == null) return;
		try {
			Files.setPosixFilePermissions(path,
				PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
		} catch (UnsupportedOperationException ignored) {
			// Non-POSIX filesystems (e.g., Windows) fall back to OS defaults.
		}
	}

	public static void terminateProcessTree(Process process, Duration grace) {
		if (process == null) return;
		var descendants = new ArrayList<ProcessHandle>();
		try {
			process.descendants().forEach(descendants::add);
		} catch (RuntimeException ignored) {}
		for (int i = descendants.size() - 1; i >= 0; i--) {
			try {
				descendants.get(i).destroy();
			} catch (RuntimeException ignored) {}
		}
		process.destroy();
		long waitMs = grace == null ? 1500L : Math.max(100L, grace.toMillis());
		boolean exited = false;
		try {
			exited = process.waitFor(waitMs, TimeUnit.MILLISECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		if (!exited || process.isAlive()) {
			for (int i = descendants.size() - 1; i >= 0; i--) {
				try {
					if (descendants.get(i).isAlive()) {
						descendants.get(i).destroyForcibly();
					}
				} catch (RuntimeException ignored) {}
			}
			process.destroyForcibly();
		}
	}

	public static void deleteRecursively(Path dir) {
		if (dir == null || !Files.exists(dir)) return;
		try (var stream = Files.walk(dir)) {
			stream.sorted(Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				} catch (IOException ignored) {
					// Best-effort cleanup for ephemeral CLI workspaces.
				}
			});
		} catch (IOException ignored) {
			// Best-effort cleanup.
		}
	}
}
