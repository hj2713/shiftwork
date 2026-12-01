package com.shiftwork.doc;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.DocumentRepository;
import com.shiftwork.database.repository.DocumentRepository.Document;
import com.shiftwork.database.repository.DocumentRepository.Revision;
import com.shiftwork.database.repository.DocumentRepository.Summary;
import com.shiftwork.document.core.DocumentContextExcerpt;
import com.shiftwork.document.core.DocumentHandler;
import com.shiftwork.document.core.DocumentHandlerRegistry;
import com.shiftwork.document.handlers.MarkdownDocumentHandler;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages company documents and delegates format parsing, normalization, and Q&A context extraction
 * to {@link DocumentHandlerRegistry}.
 */
@Service
public class DocumentService {

	private final CompanyService companies;
	private final DocumentRepository documents;
	private final AuditService audit;
	private final DocumentHandlerRegistry handlers;

	@Autowired
	public DocumentService(CompanyService companies, DocumentRepository documents,
		AuditService audit, DocumentHandlerRegistry handlers) {
		this.companies = companies;
		this.documents = documents;
		this.audit = audit;
		this.handlers = handlers;
	}

	DocumentService(CompanyService companies, DocumentRepository documents, AuditService audit) {
		this(companies, documents, audit,
			new DocumentHandlerRegistry(List.of(new MarkdownDocumentHandler()), new MarkdownDocumentHandler()));
	}

	public List<Summary> list(AuthenticatedUser user, UUID company) {
		companies.requireOwner(user, company);
		return documents.list(company);
	}

	public List<Summary> runtimeList(UUID company) {
		return documents.list(company);
	}

	public Document get(AuthenticatedUser user, UUID company, UUID id) {
		companies.requireOwner(user, company);
		return documents.find(company, id).orElseThrow(ApiException::notFound);
	}

	@Transactional
	public Document create(AuthenticatedUser user, UUID company, String title, String content) {
		return create(user, company, title, content, null, null);
	}

	@Transactional
	public Document create(AuthenticatedUser user, UUID company, String title, String content,
		UUID authorAgentId, UUID sourceRunId) {
		UUID actor = companies.requireOwner(user, company);
		String cleanTitle = TextUtils.stripToEmpty(title);
		String normalized = normalizeContent(cleanTitle, content);
		Document saved = documents.create(company, actor, authorAgentId, sourceRunId, cleanTitle, normalized);
		audit.record(company, authorAgentId, sourceRunId, actor, AuditAction.DOCUMENT_CREATED, "DOC", saved.id(), "Created document");
		return saved;
	}

	@Transactional
	public Document createForAgentRun(UUID company, UUID actorUserId, UUID authorAgentId, UUID sourceRunId,
		String title, String content) {
		String cleanTitle = TextUtils.stripToEmpty(title);
		String normalized = normalizeContent(cleanTitle, content);
		Document saved = documents.create(company, actorUserId, authorAgentId, sourceRunId, cleanTitle, normalized);
		audit.record(company, authorAgentId, sourceRunId, actorUserId, AuditAction.DOCUMENT_CREATED, "DOC",
			saved.id(), "Published artifact from agent run");
		return saved;
	}

	@Transactional
	public Document update(AuthenticatedUser user, UUID company, UUID id, String title, String content) {
		return update(user, company, id, title, content, null, null);
	}

	@Transactional
	public Document update(AuthenticatedUser user, UUID company, UUID id, String title, String content,
		UUID authorAgentId, UUID sourceRunId) {
		UUID actor = companies.requireOwner(user, company);
		String cleanTitle = title == null ? null : title.strip();
		String normalized = content == null ? null : normalizeContent(cleanTitle, content);
		Document saved = documents.update(company, id, actor, authorAgentId, sourceRunId, cleanTitle, normalized)
			.orElseThrow(ApiException::notFound);
		audit.record(company, authorAgentId, sourceRunId, actor, AuditAction.DOCUMENT_UPDATED, "DOC", id, "Updated document");
		return saved;
	}

	public List<Revision> revisions(AuthenticatedUser user, UUID company, UUID docId) {
		companies.requireOwner(user, company);
		documents.find(company, docId).orElseThrow(ApiException::notFound);
		return documents.revisions(company, docId);
	}

	@Transactional
	public Document restoreRevision(AuthenticatedUser user, UUID company, UUID docId, UUID revisionId) {
		UUID actor = companies.requireOwner(user, company);
		documents.find(company, docId).orElseThrow(ApiException::notFound);
		Document restored = documents.restoreRevision(company, docId, revisionId, actor)
			.orElseThrow(ApiException::notFound);
		audit.record(company, null, null, actor, "document.restored", "DOC", docId,
			"Restored document revision to version " + restored.version());
		return restored;
	}

	public DocumentContextExcerpt extractContextForQuestion(AuthenticatedUser user, UUID company, UUID docId,
		String question, int maxChars) {
		Document doc = get(user, company, docId);
		DocumentHandler handler = handlers.resolve(doc.title(), null);
		return handler.extractContextForQuery(doc.title(), doc.content(), question, maxChars);
	}

	private String normalizeContent(String title, String rawContent) {
		try {
			return handlers.resolve(title, null).normalizeForStorage(rawContent);
		} catch (IllegalArgumentException ex) {
			throw ApiException.invalid("INVALID_DOCUMENT_CONTENT", ex.getMessage());
		}
	}
}
