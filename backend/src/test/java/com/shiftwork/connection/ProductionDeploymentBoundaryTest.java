package com.shiftwork.connection;

import com.shiftwork.adapter.cli.CliAdapterRegistry;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ConnectionRepository;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ConnectionScope;
import com.shiftwork.domain.ProviderKind;
import com.shiftwork.security.SecretVaultService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductionDeploymentBoundaryTest {

	@Test
	void blocksLocalPlaintextModesForNonLocalProfilesDeploymentModeAndPublicOrigins(@TempDir Path tempDir) {
		var vault = new SecretVaultService("", new MockEnvironment());

		for (String profile : List.of("prod", "production", "staging", "cloud")) {
			MockEnvironment env = new MockEnvironment().withProperty("dummy", "1");
			env.setActiveProfiles(profile);
			var props = new ChatGptAuthProperties(env, vault, "local", true, true,
				tempDir.toString(), "", "", "", "", "", "", "", "");
			assertFalse(props.isLocalChatGptAvailable(), "Profile " + profile + " must disable local ChatGPT");
			assertFalse(props.isLocalCliAvailable(), "Profile " + profile + " must disable local CLI");
		}

		var cloudModeProps = new ChatGptAuthProperties(new MockEnvironment(), vault, "production", true, true,
			tempDir.toString(), "", "", "", "", "", "", "", "");
		assertFalse(cloudModeProps.isLocalChatGptAvailable());
		assertFalse(cloudModeProps.isLocalCliAvailable());

		var publicOriginProps = new ChatGptAuthProperties(new MockEnvironment(), vault, "local", true, true,
			tempDir.toString(), "https://app.shiftwork.ai", "", "", "", "", "", "", "");
		assertFalse(publicOriginProps.isLocalChatGptAvailable());
		assertFalse(publicOriginProps.isLocalCliAvailable());

		var localLoopbackProps = new ChatGptAuthProperties(new MockEnvironment(), vault, "local", true, true,
			tempDir.toString(), "http://localhost:5173", "", "", "", "", "", "", "");
		assertTrue(localLoopbackProps.isLocalChatGptAvailable());
		assertTrue(localLoopbackProps.isLocalCliAvailable());
	}

	@Test
	void refusesToWriteCodexPlaintextConfigOrCreateLocalHostConnectionOutsideLocalDev(@TempDir Path tempDir) {
		MockEnvironment prodEnv = new MockEnvironment();
		prodEnv.setActiveProfiles("prod");
		var vault = new SecretVaultService("", new MockEnvironment());
		var props = new ChatGptAuthProperties(prodEnv, vault, "local", true, true,
			tempDir.toString(), "", "", "", "", "", "", "", "");
		var store = new LocalCliCredentialStore(props, new CliAdapterRegistry(List.of()));

		UUID attemptId = UUID.randomUUID();
		UUID connectionId = UUID.randomUUID();

		ApiException attemptEx = assertThrows(ApiException.class,
			() -> store.prepareAttemptHome(CliKind.CODEX, attemptId));
		assertEquals(HttpStatus.FORBIDDEN, attemptEx.status());
		assertEquals("LOCAL_CREDENTIAL_MODE_DISABLED", attemptEx.code());
		assertFalse(Files.exists(store.attemptDir(CliKind.CODEX, attemptId)));

		ApiException installEx = assertThrows(ApiException.class,
			() -> store.installCodexCredentials(connectionId, tempDir));
		assertEquals(HttpStatus.FORBIDDEN, installEx.status());
		assertFalse(Files.exists(store.connectionDir(CliKind.CODEX, connectionId).resolve("config.toml")));

		CurrentUserService users = mock(CurrentUserService.class);
		UUID ownerId = UUID.randomUUID();
		when(users.resolveOrCreateUserId(any())).thenReturn(ownerId);
		ConnectionService service = new ConnectionService(mock(ConnectionRepository.class), users,
			mock(CompanyService.class), vault, props, store, true);

		AuthenticatedUser caller = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", java.time.Instant.now());
		ApiException createEx = assertThrows(ApiException.class, () -> service.create(caller, null,
			new ConnectionController.Create("Local Codex", ProviderKind.OPENAI,
				ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION, ConnectionScope.USER_PERSONAL,
				null, null, null, null, false, null)));
		assertEquals(HttpStatus.FORBIDDEN, createEx.status());
		assertEquals("LOCAL_CREDENTIAL_MODE_DISABLED", createEx.code());
	}
}
