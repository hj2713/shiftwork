package com.shiftwork.audit;

import com.shiftwork.audit.core.AuditService;
import com.shiftwork.audit.errors.ApiExceptionErrorMapper;
import com.shiftwork.audit.errors.ServiceErrorNormalizer;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.domain.AuditCategory;
import com.shiftwork.domain.AuditEvent;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class AuditAndErrorNormalizerTest {

	@Test
	void normalizesComplexJsonErrorsIntoShortRedactedOneLinersAndRecordsAudit() {
		List<String> recorded = new ArrayList<>();
		AuditRepository fakeRepo = new AuditRepository() {
			@Override public void record(UUID c, UUID a, UUID r, UUID actor, String action, String type, UUID entity, String summary) {
				recorded.add(action + "|" + type + "|" + summary);
			}
			@Override public List<AuditEvent> activity(UUID c, UUID a, String action, String entityType, Instant from, Instant to, UUID u) {
				return List.of();
			}
		};

		var redactor = new OutputRedactor();
		var audit = new AuditService(fakeRepo, redactor);
		var normalizer = new ServiceErrorNormalizer(List.of(new ApiExceptionErrorMapper()), redactor, JsonMapper.builder().build());

		String verboseUpstream = "{\"error\":{\"message\":\"Invalid key Bearer sk-1234567890abcdef1234567890\\nline 2\",\"type\":\"auth_error\"}}";
		var normalized = normalizer.normalizeUpstreamHttp("Anthropic", 401, null, verboseUpstream);

		assertEquals(RunFailureKind.AUTH_EXPIRED, normalized.failureKind());
		assertFalse(normalized.shortSummary().contains("\n"));
		assertFalse(normalized.shortSummary().contains("sk-1234567890"));
		assertTrue(normalized.shortSummary().contains("[REDACTED_SECRET]"));

		audit.recordServiceError(UUID.randomUUID(), null, null, null, null, normalized);
		assertEquals(1, recorded.size());
		assertTrue(recorded.get(0).startsWith("service.error|" + AuditCategory.SYSTEM.name() + "|[Anthropic]"));
	}
}
