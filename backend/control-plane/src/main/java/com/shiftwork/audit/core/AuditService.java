package com.shiftwork.audit.core;

import com.shiftwork.common.util.TextUtils;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.domain.AuditCategory;
import com.shiftwork.domain.AuditEvent;
import com.shiftwork.domain.NormalizedServiceError;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Centralized audit activity recorder with secret redaction and structured category logging.
 */
@Service
public class AuditService {

	private static final Logger AUDIT_LOG = LoggerFactory.getLogger("com.shiftwork.audit");

	private final AuditRepository audit;
	private final OutputRedactor redactor;

	public AuditService(AuditRepository audit, OutputRedactor redactor) {
		this.audit = audit;
		this.redactor = redactor;
	}

	public void record(UUID company, UUID agent, UUID run, UUID actor, String action,
		String entityType, UUID entityId, String summary) {
		String safeSummary = TextUtils.truncate(redactor.redact(TextUtils.singleLine(summary)), 500);
		audit.record(company, agent, run, actor, action, entityType, entityId, safeSummary);
		AUDIT_LOG.debug("audit action={} category={} entity={} company={} agent={} run={}",
			action, entityType, entityId, company, agent, run);
	}

	public void recordCategory(AuditCategory category, UUID company, UUID agent, UUID run, UUID actor,
		String action, UUID entityId, String summary) {
		String entityType = category == null ? AuditCategory.SYSTEM.name() : category.name();
		record(company, agent, run, actor, action, entityType, entityId, summary);
	}

	public void recordServiceError(UUID company, UUID agent, UUID run, UUID actor,
		UUID entityId, NormalizedServiceError error) {
		if (error == null) return;
		String line = "[" + error.serviceName() + "] " + error.shortSummary();
		record(company, agent, run, actor, AuditAction.SERVICE_ERROR, AuditCategory.SYSTEM.name(), entityId, line);
	}

	public List<AuditEvent> activity(UUID company, UUID agent, String action, String entityType,
		Instant from, Instant to, UUID user) {
		return audit.activity(company, agent, action, entityType, from, to, user);
	}
}
