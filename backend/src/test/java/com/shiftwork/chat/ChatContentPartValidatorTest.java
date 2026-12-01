package com.shiftwork.chat;

import com.shiftwork.chat.content.ChatContentPartParser;
import com.shiftwork.chat.content.ChatContentPartValidator;
import com.shiftwork.domain.ChatModels.ChatContentPart;
import com.shiftwork.domain.ChatModels.ToolCallTraceSummary;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.security.OutputRedactor;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ChatContentPartValidatorTest {
	private final JsonMapper json = JsonMapper.builder().build();
	private final OutputRedactor redactor = new OutputRedactor();
	private final ChatContentPartValidator validator = new ChatContentPartValidator(redactor, json);
	private final ChatContentPartParser parser = new ChatContentPartParser(validator, redactor, json);

	@Test
	void parsesAndValidatesOrderedRichPartsWithServerProvenance() {
		UUID companyId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		UUID traceId = UUID.randomUUID();
		UUID spoofedRunId = UUID.randomUUID();

		String output = """
			Here is the weekly breakdown:

			```shiftwork-part
			{
			  "version": 1,
			  "id": "rev-chart",
			  "type": "chart",
			  "title": "Weekly Signups",
			  "data": {
			    "chartKind": "line",
			    "xKey": "week",
			    "yLabel": "Signups",
			    "series": [{"key": "signups", "label": "Signups", "colorToken": "cobalt"}],
			    "points": [{"week": "W1", "signups": 120}, {"week": "W2", "signups": 168}]
			  },
			  "provenance": {
			    "sourceType": "TOOL_CALL",
			    "runId": "__SPOOFED_RUN_ID__",
			    "toolKind": "GMAIL_READONLY",
			    "label": "Inbox invoices"
			  }
			}
			```

			And a summary dashboard:

			```shiftwork-part
			{
			  "version": 1,
			  "type": "dashboard",
			  "title": "KPI Snapshot",
			  "data": {
			    "columns": 2,
			    "gap": "md",
			    "children": [
			      {
			        "version": 1,
			        "type": "metric_cards",
			        "data": {
			          "cards": [{"label": "MRR", "value": 14200, "formattedValue": "$14,200", "delta": "+12%", "trend": "up"}]
			        }
			      },
			      {
			        "version": 1,
			        "type": "table",
			        "title": "Top Accounts",
			        "data": {
			          "columns": [{"key": "name", "label": "Account"}, {"key": "mrr", "label": "MRR", "align": "right"}],
			          "rows": [{"name": "Acme", "mrr": "$4,200"}]
			        }
			      }
			    ]
			  }
			}
			```
			""".replace("__SPOOFED_RUN_ID__", spoofedRunId.toString());

		var executedTools = List.of(
			new ToolCallTraceSummary(ToolKind.GMAIL_READONLY, "SEARCH", "alice@gmail.com", true, "2 messages"));
		var parsed = parser.parse(output, companyId, runId, traceId, executedTools);

		assertTrue(parsed.warnings().isEmpty(), parsed.warnings().toString());
		assertEquals(4, parsed.contentParts().size());
		assertEquals("text", parsed.contentParts().get(0).type());
		assertEquals("chart", parsed.contentParts().get(1).type());
		assertEquals("rev-chart", parsed.contentParts().get(1).id());
		assertEquals("text", parsed.contentParts().get(2).type());
		assertEquals("dashboard", parsed.contentParts().get(3).type());

		// Server binds real runId/traceId and verifies tool provenance against executedTools
		var prov = parsed.contentParts().get(1).provenance();
		assertEquals(runId, prov.runId());
		assertEquals(traceId, prov.traceId());
		assertEquals("TOOL_CALL", prov.sourceType());
		assertEquals("alice@gmail.com", prov.accountLabel());
		assertTrue(prov.verified());

		// bodyText retains clean prose without raw shiftwork-part JSON
		assertTrue(parsed.bodyText().contains("Here is the weekly breakdown:"));
		assertTrue(parsed.bodyText().contains("And a summary dashboard:"));
		assertFalse(parsed.bodyText().contains("shiftwork-part"));
	}

	@Test
	void rejectsUnsafeHtmlExternalMediaNestedDashboardsAndUnverifiedToolClaims() throws Exception {
		UUID companyId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		UUID traceId = UUID.randomUUID();
		UUID mediaId = UUID.randomUUID();

		// 1. Unknown version and unsafe HTML/script
		var badVersion = validator.validateNode(json.readTree("""
			{"version":2,"type":"text","data":{"text":"hello"}}
			"""), "p0", companyId, runId, traceId, List.of());
		assertTrue(badVersion.part().isEmpty());

		var scriptPart = validator.validateNode(json.readTree("""
			{"version":1,"type":"text","data":{"text":"<script>alert(1)</script>"}}
			"""), "p1", companyId, runId, traceId, List.of());
		assertTrue(scriptPart.part().isEmpty());

		// 2. External media URL blocked; internal company mediaId URL accepted
		var externalImg = validator.validateNode(json.readTree("""
			{"version":1,"type":"image","data":{"mediaId":"%s","url":"https://evil.example/track.png","mimeType":"image/png"}}
			""".formatted(mediaId)), "p2", companyId, runId, traceId, List.of());
		assertTrue(externalImg.part().isEmpty());

		var safeImg = validator.validateNode(json.readTree("""
			{"version":1,"type":"image","data":{"mediaId":"%s","mimeType":"image/png","alt":"Chart"}}
			""".formatted(mediaId)), "p2b", companyId, runId, traceId, List.of());
		assertTrue(safeImg.part().isPresent());
		assertEquals("/api/companies/" + companyId + "/chat/media/" + mediaId, safeImg.part().get().data().get("url"));

		// 3. Nested dashboard blocked
		var nestedDash = validator.validateNode(json.readTree("""
			{"version":1,"type":"dashboard","data":{"children":[{"version":1,"type":"dashboard","data":{"children":[]}}]}}
			"""), "p3", companyId, runId, traceId, List.of());
		assertTrue(nestedDash.part().isEmpty());

		// 4. Unverified tool claim becomes verified=false when no matching tool executed
		var spoofedTool = validator.validateNode(json.readTree("""
			{"version":1,"type":"metric_cards","data":{"cards":[{"label":"Emails","value":5}]},"provenance":{"sourceType":"TOOL_CALL","toolKind":"GMAIL_READONLY"}}
			"""), "p4", companyId, runId, traceId, List.of());
		assertTrue(spoofedTool.part().isPresent());
		assertFalse(spoofedTool.part().get().provenance().verified());
		assertEquals("RUN_OUTPUT", spoofedTool.part().get().provenance().sourceType());

		// 5. Fallback when output contains only an invalid shiftwork-part block
		var invalidOnly = parser.parse("```shiftwork-part\n{\"version\":1,\"type\":\"html\",\"html\":\"<b>bad</b>\"}\n```",
			companyId, runId, traceId, List.of());
		assertTrue(invalidOnly.contentParts().isEmpty());
		assertFalse(invalidOnly.warnings().isEmpty());
		assertEquals("(Completed)", invalidOnly.bodyText());
	}
}
