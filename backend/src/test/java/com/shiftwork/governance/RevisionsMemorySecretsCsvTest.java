package com.shiftwork.governance;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.AgentMemoryRepository;
import com.shiftwork.database.repository.AgentMemoryRepository.MemoryEntry;
import com.shiftwork.database.repository.AgentSecretRepository;
import com.shiftwork.database.repository.AgentSecretRepository.SecretSummary;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.database.repository.DocumentRepository;
import com.shiftwork.database.repository.DocumentRepository.Document;
import com.shiftwork.database.repository.DocumentRepository.Revision;
import com.shiftwork.doc.DocumentService;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.security.SecretVaultService;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RevisionsMemorySecretsCsvTest {

	@Test
	void supportsDocumentCoAuthoringRevisionsAndRestore() {
		DocumentRepository repo = mock(DocumentRepository.class);
		CompanyService companies = mock(CompanyService.class);
		AuditService audit = new AuditService(mock(AuditRepository.class), new OutputRedactor());
		DocumentService docs = new DocumentService(companies, repo, audit,
			new com.shiftwork.document.core.DocumentHandlerRegistry(
				List.of(new com.shiftwork.document.handlers.MarkdownDocumentHandler()),
				new com.shiftwork.document.handlers.MarkdownDocumentHandler()));

		UUID ownerId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID docId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		UUID revId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());
		when(companies.requireOwner(user, companyId)).thenReturn(ownerId);

		Document v2 = new Document(docId, companyId, "Runbook", docId.toString(), "# v2", 2,
			Instant.now(), Instant.now(), agentId, runId, "Ops Bot");
		when(repo.update(companyId, docId, ownerId, agentId, runId, "Runbook", "# v2"))
			.thenReturn(Optional.of(v2));

		Document saved = docs.update(user, companyId, docId, "Runbook", "# v2", agentId, runId);
		assertEquals(agentId, saved.authorAgentId());
		assertEquals("Ops Bot", saved.authorLabel());

		when(repo.find(companyId, docId)).thenReturn(Optional.of(v2));
		when(repo.revisions(companyId, docId)).thenReturn(List.of(
			new Revision(revId, 1, "Runbook", "# v1", "Owner", null, null, Instant.now())));
		Document v3 = new Document(docId, companyId, "Runbook", docId.toString(), "# v1", 3,
			Instant.now(), Instant.now(), null, null, "Owner");
		when(repo.restoreRevision(companyId, docId, revId, ownerId)).thenReturn(Optional.of(v3));

		assertEquals(1, docs.revisions(user, companyId, docId).size());
		Document restored = docs.restoreRevision(user, companyId, docId, revId);
		assertEquals(3, restored.version());
		assertEquals("# v1", restored.content());
	}

	@Test
	void bindsAgentSecretsWithoutExposingValuesAndManagesWorkingMemory() {
		byte[] rawKey = new byte[32];
		for (int i = 0; i < rawKey.length; i++) rawKey[i] = (byte) (i + 3);
		SecretVaultService vault = new SecretVaultService(Base64.getEncoder().encodeToString(rawKey), new MockEnvironment());
		CompanyService companies = mock(CompanyService.class);
		AgentService agents = mock(AgentService.class);
		AuditRepository auditRepo = mock(AuditRepository.class);
		AtomicReference<String> lastAuditSummary = new AtomicReference<>();
		doAnswer(inv -> {
			lastAuditSummary.set(inv.getArgument(7));
			return null;
		}).when(auditRepo).record(any(), any(), any(), any(), any(), any(), any(), any());
		AuditService audit = new AuditService(auditRepo, new OutputRedactor());

		AgentSecretRepository secretRepo = mock(AgentSecretRepository.class);
		AgentSecretService secrets = new AgentSecretService(secretRepo, companies, agents, vault, audit);

		UUID ownerId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());
		when(companies.requireOwner(user, companyId)).thenReturn(ownerId);

		assertThrows(ApiException.class, () -> secrets.bind(user, companyId, agentId, "bad-alias!", "val12345"));

		when(secretRepo.upsert(eq(companyId), eq(agentId), eq(ownerId), eq("GITHUB_TOKEN"), any(), any(), eq("7890")))
			.thenReturn(new SecretSummary(UUID.randomUUID(), agentId, "GITHUB_TOKEN", "…7890", Instant.now(), Instant.now()));

		SecretSummary bound = secrets.bind(user, companyId, agentId, "GITHUB_TOKEN", "ghp_supersecret_7890");
		assertEquals("…7890", bound.maskedLast4());
		assertNotNull(lastAuditSummary.get());
		assertFalse(lastAuditSummary.get().contains("ghp_supersecret"));
		verify(secretRepo).upsert(eq(companyId), eq(agentId), eq(ownerId), eq("GITHUB_TOKEN"),
			argThat(cipher -> cipher != null && cipher.length > 0), any(), eq("7890"));

		// Working memory CRUD
		AgentMemoryRepository memoryRepo = mock(AgentMemoryRepository.class);
		AgentMemoryService memories = new AgentMemoryService(memoryRepo, companies, agents, audit);
		when(memoryRepo.upsert(companyId, agentId, "tone", "Concise", ownerId))
			.thenReturn(new MemoryEntry(UUID.randomUUID(), agentId, "tone", "Concise", Instant.now()));
		MemoryEntry entry = memories.upsert(user, companyId, agentId, "tone", "Concise");
		assertEquals("Concise", entry.content());

		when(memoryRepo.delete(companyId, agentId, "repo/branch%note")).thenReturn(true);
		memories.delete(user, companyId, agentId, "repo/branch%note");
		verify(memoryRepo).delete(companyId, agentId, "repo/branch%note");

		UUID entryId = entry.id();
		when(memoryRepo.deleteById(companyId, agentId, entryId)).thenReturn(true);
		memories.deleteById(user, companyId, agentId, entryId);
		verify(memoryRepo).deleteById(companyId, agentId, entryId);
	}
}
