package com.shiftwork.database.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DocumentRepository extends ShiftworkRepository {
	record Summary(UUID id, UUID companyId, String title, String slug, int version, Instant updatedAt) {}
	record Document(UUID id, UUID companyId, String title, String slug, String content, int version,
		Instant createdAt, Instant updatedAt, UUID authorAgentId, UUID sourceRunId, String authorLabel) {
		public Document(UUID id, UUID companyId, String title, String slug, String content, int version,
			Instant createdAt, Instant updatedAt) {
			this(id, companyId, title, slug, content, version, createdAt, updatedAt, null, null, null);
		}
	}
	record Revision(UUID id, int version, String title, String content, String authorLabel,
		UUID authorAgentId, UUID sourceRunId, Instant createdAt) {}

	List<Summary> list(UUID company);
	Optional<Document> find(UUID company, UUID id);
	Document create(UUID company, UUID owner, String title, String content);
	default Document create(UUID company, UUID owner, UUID agentId, UUID sourceRunId, String title, String content) {
		return create(company, owner, title, content);
	}
	Optional<Document> update(UUID company, UUID id, String title, String content);
	default Optional<Document> update(UUID company, UUID id, UUID owner, UUID agentId, UUID sourceRunId,
		String title, String content) {
		return update(company, id, title, content);
	}
	default List<Revision> revisions(UUID company, UUID docId) { return List.of(); }
	default Optional<Document> restoreRevision(UUID company, UUID docId, UUID revisionId, UUID owner) { return Optional.empty(); }
}
