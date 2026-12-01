package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresDocumentRepository implements DocumentRepository {
	private static final String DOC_SELECT = """
		select d.*, coalesce(a.name, u.display_name, u.email) as author_label
		  from shiftwork_work.company_documents d
		  left join shiftwork_auth.users u on u.id = d.created_by_user_id
		  left join shiftwork_agent.agents a on a.id = d.created_by_agent_id
		""";

	private final DSLContext db;

	PostgresDocumentRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public List<Summary> list(UUID company) {
		return db.fetch("""
			select id, title, slug, version, updated_at from shiftwork_work.company_documents
			where company_id = ? order by updated_at desc, id
			""", company).map(r -> new Summary(r.get("id", UUID.class), company, r.get("title", String.class),
			r.get("slug", String.class), r.get("version", int.class), r.get("updated_at", Instant.class)));
	}

	@Override
	public Optional<Document> find(UUID company, UUID id) {
		return db.fetchOptional(DOC_SELECT + " where d.company_id = ? and d.id = ?", company, id)
			.map(PostgresDocumentRepository::document);
	}

	@Override
	@Transactional
	public Document create(UUID company, UUID owner, String title, String content) {
		return create(company, owner, null, null, title, content);
	}

	@Override
	@Transactional
	public Document create(UUID company, UUID owner, UUID agentId, UUID sourceRunId, String title, String content) {
		UUID id = UUID.randomUUID();
		db.execute("""
			insert into shiftwork_work.company_documents(id, company_id, title, slug, content, created_by_user_id, created_by_agent_id, source_run_id)
			values (?, ?, ?, ?, ?, ?, ?, ?)
			""", id, company, title, id.toString(), content, owner, agentId, sourceRunId);
		Document saved = find(company, id).orElseThrow();
		recordRevision(saved, owner);
		return saved;
	}

	@Override
	@Transactional
	public Optional<Document> update(UUID company, UUID id, String title, String content) {
		return update(company, id, null, null, null, title, content);
	}

	@Override
	@Transactional
	public Optional<Document> update(UUID company, UUID id, UUID owner, UUID agentId, UUID sourceRunId,
		String title, String content) {
		int updated = db.execute("""
			update shiftwork_work.company_documents
			   set title = coalesce(cast(? as text), title),
			       content = ?,
			       created_by_user_id = coalesce(cast(? as uuid), created_by_user_id),
			       created_by_agent_id = cast(? as uuid),
			       source_run_id = cast(? as uuid),
			       version = version + 1,
			       updated_at = now()
			 where company_id = ? and id = ?
			""", title, content, owner, agentId, sourceRunId, company, id);
		if (updated != 1) return Optional.empty();
		Document saved = find(company, id).orElseThrow();
		recordRevision(saved, owner);
		return Optional.of(saved);
	}

	@Override
	public List<Revision> revisions(UUID company, UUID docId) {
		return db.fetch("""
			select id, version, title, content, author_label, author_agent_id, source_run_id, created_at
			  from shiftwork_work.document_revisions
			 where company_id = ? and document_id = ?
			 order by version desc
			""", company, docId).map(r -> new Revision(
			r.get("id", UUID.class),
			r.get("version", int.class),
			r.get("title", String.class),
			r.get("content", String.class),
			r.get("author_label", String.class),
			r.get("author_agent_id", UUID.class),
			r.get("source_run_id", UUID.class),
			r.get("created_at", Instant.class)));
	}

	@Override
	@Transactional
	public Optional<Document> restoreRevision(UUID company, UUID docId, UUID revisionId, UUID owner) {
		var rev = db.fetchOptional("""
			select title, content
			  from shiftwork_work.document_revisions
			 where company_id = ? and document_id = ? and id = ?
			""", company, docId, revisionId);
		if (rev.isEmpty()) return Optional.empty();
		return update(company, docId, owner, null, null, rev.get().get(0, String.class), rev.get().get(1, String.class));
	}

	private void recordRevision(Document doc, UUID owner) {
		OffsetDateTime createdAt = doc.updatedAt() == null ? null : OffsetDateTime.ofInstant(doc.updatedAt(), ZoneOffset.UTC);
		db.execute("""
			insert into shiftwork_work.document_revisions(
			  document_id, company_id, version, title, content, author_user_id, author_agent_id, source_run_id, author_label, created_at)
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, coalesce(cast(? as timestamptz), clock_timestamp()))
			on conflict (document_id, version) do nothing
			""", doc.id(), doc.companyId(), doc.version(), doc.title(), doc.content(),
			owner, doc.authorAgentId(), doc.sourceRunId(), doc.authorLabel(), createdAt);
	}

	private static Document document(Record row) {
		return new Document(row.get("id", UUID.class), row.get("company_id", UUID.class), row.get("title", String.class),
			row.get("slug", String.class), row.get("content", String.class), row.get("version", int.class),
			row.get("created_at", Instant.class), row.get("updated_at", Instant.class),
			row.get("created_by_agent_id", UUID.class), row.get("source_run_id", UUID.class),
			row.get("author_label", String.class));
	}
}
