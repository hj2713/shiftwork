package com.shiftwork.doc;

import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.database.repository.CompanyRepository;
import com.shiftwork.database.repository.DocumentRepository;
import com.shiftwork.document.core.DocumentHandlerRegistry;
import com.shiftwork.document.handlers.JsonDocumentHandler;
import com.shiftwork.document.handlers.MarkdownDocumentHandler;
import com.shiftwork.document.handlers.PlainTextDocumentHandler;
import com.shiftwork.domain.AuditEvent;
import com.shiftwork.domain.DocumentType;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class DocumentEngineTest {

	@Test
	void detectsTypesNormalizesJsonAndExtractsQueryContext() {
		JsonMapper json = JsonMapper.builder().build();
		var markdown = new MarkdownDocumentHandler();
		var registry = new DocumentHandlerRegistry(
			List.of(markdown, new PlainTextDocumentHandler(), new JsonDocumentHandler(json)),
			markdown
		);

		assertEquals(DocumentType.JSON, DocumentType.detect("config.json", null));
		assertEquals(DocumentType.PLAIN_TEXT, DocumentType.detect("notes.txt", null));
		assertEquals(DocumentType.MARKDOWN, DocumentType.detect("Runbook", null));

		String pretty = registry.resolve("config.json", null).normalizeForStorage("{\"a\":1,\"b\":2}");
		assertTrue(pretty.contains("\n"));
		assertThrows(IllegalArgumentException.class,
			() -> registry.resolve("config.json", null).normalizeForStorage("{invalid"));

		String longDoc = "Intro section.\n".repeat(100) + "Important deployment token rotation guide here." + "\nEnd.".repeat(100);
		var excerpt = registry.resolve("guide.md", null)
			.extractContextForQuery("guide.md", longDoc, "rotation guide", 200);
		assertTrue(excerpt.truncated());
		assertTrue(excerpt.excerpt().contains("rotation guide"));
	}

	@Test
	void documentServiceOperatesPurelyInMemoryWithoutDatabase() {
		UUID userId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.test", UUID.randomUUID(), "a@b.test", "Alice", Instant.now());

		Map<UUID, DocumentRepository.Document> store = new ConcurrentHashMap<>();
		DocumentRepository fakeRepo = new DocumentRepository() {
			@Override public List<Summary> list(UUID company) {
				return store.values().stream()
					.map(d -> new Summary(d.id(), d.companyId(), d.title(), d.slug(), d.version(), d.updatedAt())).toList();
			}
			@Override public Optional<Document> find(UUID company, UUID id) { return Optional.ofNullable(store.get(id)); }
			@Override public Document create(UUID company, UUID owner, String title, String content) {
				Document doc = new Document(UUID.randomUUID(), company, title, "slug", content, 1, Instant.now(), Instant.now());
				store.put(doc.id(), doc);
				return doc;
			}
			@Override public Optional<Document> update(UUID company, UUID id, String title, String content) {
				return Optional.ofNullable(store.get(id)).map(existing -> {
					Document next = new Document(existing.id(), company, title == null ? existing.title() : title,
						existing.slug(), content == null ? existing.content() : content, existing.version() + 1,
						existing.createdAt(), Instant.now());
					store.put(id, next);
					return next;
				});
			}
		};

		var companies = new CompanyServiceStub(userId, companyId);
		var audit = new AuditService(new NoopAuditRepo(), new OutputRedactor());
		var registry = new DocumentHandlerRegistry(
			List.of(new MarkdownDocumentHandler(), new JsonDocumentHandler(JsonMapper.builder().build())),
			new MarkdownDocumentHandler());
		var service = new DocumentService(companies, fakeRepo, audit, registry);

		var created = service.create(user, companyId, "settings.json", "{\"env\":\"prod\"}");
		assertEquals("settings.json", created.title());
		assertTrue(created.content().contains("\n"));

		var excerpt = service.extractContextForQuestion(user, companyId, created.id(), "prod", 500);
		assertTrue(excerpt.excerpt().contains("prod"));
	}

	private static final class CompanyServiceStub extends CompanyService {
		CompanyServiceStub(UUID ownerId, UUID companyId) {
			super(null, new CompanyRepository() {
				@Override public Company createOwnedCompany(UUID ownerUserId, String name, String goal) { return null; }
				@Override public List<Company> listOwnedBy(UUID ownerUserId) { return List.of(); }
				@Override public Optional<Company> findOwnedBy(UUID cid, UUID oid) {
					return cid.equals(companyId) && oid.equals(ownerId)
						? Optional.of(new Company(cid, "Acme", null, Instant.now())) : Optional.empty();
				}
				@Override public Optional<Company> updateOwnedBy(UUID cid, UUID oid, String name, String goal) { return Optional.empty(); }
				@Override public Optional<Workspace> openOwnedBy(UUID cid, UUID oid) { return Optional.empty(); }
			}, (user, cid) -> ownerId);
		}
	}

	private static final class NoopAuditRepo implements AuditRepository {
		@Override public void record(UUID c, UUID a, UUID r, UUID actor, String action, String type, UUID entity, String summary) {}
		@Override public List<AuditEvent> activity(UUID c, UUID a, String action, String entityType, Instant from, Instant to, UUID u) { return List.of(); }
	}
}
