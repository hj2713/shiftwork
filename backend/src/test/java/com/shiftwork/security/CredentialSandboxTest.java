package com.shiftwork.security;

import com.shiftwork.common.process.CredentialSandbox;
import com.shiftwork.common.process.ProcessUtils;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CredentialSandboxTest {

	@TempDir
	Path tempDir;

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void createsOwnerOnly0700DirectoriesAndScrubsInheritedCredentialsFromSubprocesses() throws Exception {
		Path sourceCreds = tempDir.resolve("source-creds");
		Files.createDirectories(sourceCreds);
		Files.writeString(sourceCreds.resolve("auth.json"), "{\"token\":\"authorized-only\"}", StandardCharsets.UTF_8);

		Path rootCaptured;
		try (CredentialSandbox sandbox = CredentialSandbox.create("shiftwork-sandbox-test-")) {
			rootCaptured = sandbox.layout().root();
			assertOwnerOnlyDir(sandbox.layout().root());
			assertOwnerOnlyDir(sandbox.layout().homeDir());
			assertOwnerOnlyDir(sandbox.layout().xdgConfigHome());
			assertOwnerOnlyDir(sandbox.layout().xdgDataHome());
			assertOwnerOnlyDir(sandbox.layout().xdgCacheHome());
			assertOwnerOnlyDir(sandbox.layout().tmpDir());
			assertOwnerOnlyDir(sandbox.layout().providerHomeDir());

			CredentialSandbox.copyAuthorizedState(sourceCreds, sandbox.providerHomeDir());
			Path stagedAuth = sandbox.providerHomeDir().resolve("auth.json");
			assertTrue(Files.isRegularFile(stagedAuth));
			assertEquals(
				Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
				Files.getPosixFilePermissions(stagedAuth)
			);

			String python = ProcessUtils.resolveBinary("python3");
			assertNotNull(python, "python3 is required for subprocess env check");
			ProcessBuilder pb = new ProcessBuilder(
				python, "-c",
				"import os, json; print(json.dumps({k: os.environ.get(k) for k in "
					+ "['HOME','XDG_CONFIG_HOME','XDG_DATA_HOME','CODEX_HOME',"
					+ "'OPENAI_API_KEY','ANTHROPIC_API_KEY','GEMINI_API_KEY',"
					+ "'CLAUDE_CODE_OAUTH_TOKEN','GH_TOKEN','SHIFTWORK_VAULT_KEY','SPRING_DATASOURCE_PASSWORD']}))"
			);
			pb.environment().put("OPENAI_API_KEY", "sk-ambient-openai");
			pb.environment().put("ANTHROPIC_API_KEY", "sk-ant-ambient");
			pb.environment().put("GEMINI_API_KEY", "AIzaAmbientKey");
			pb.environment().put("CLAUDE_CODE_OAUTH_TOKEN", "oauth-ambient");
			pb.environment().put("GH_TOKEN", "ghp_ambient");
			pb.environment().put("SHIFTWORK_VAULT_KEY", "vault-secret");
			pb.environment().put("SPRING_DATASOURCE_PASSWORD", "db-secret");

			CredentialSandbox.applyIsolatedEnvironment(
				pb.environment(),
				sandbox.layout(),
				Map.of("CODEX_HOME", sandbox.providerHomeDir().toString())
			);

			Process process = pb.start();
			String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
			assertEquals(0, process.waitFor());

			assertTrue(out.contains(sandbox.homeDir().toString()), out);
			assertTrue(out.contains(sandbox.layout().xdgConfigHome().toString()), out);
			assertTrue(out.contains(sandbox.layout().xdgDataHome().toString()), out);
			assertTrue(out.contains(sandbox.providerHomeDir().toString()), out);
			assertFalse(out.contains("sk-ambient-openai"), out);
			assertFalse(out.contains("sk-ant-ambient"), out);
			assertFalse(out.contains("AIzaAmbientKey"), out);
			assertFalse(out.contains("oauth-ambient"), out);
			assertFalse(out.contains("ghp_ambient"), out);
			assertFalse(out.contains("vault-secret"), out);
			assertFalse(out.contains("db-secret"), out);
		}
		assertFalse(Files.exists(rootCaptured), "Sandbox must be deleted on close");
	}

	private static void assertOwnerOnlyDir(Path path) throws Exception {
		assertEquals(
			Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
			Files.getPosixFilePermissions(path),
			"Expected 0o700 permissions on " + path
		);
	}
}
