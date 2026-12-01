package com.shiftwork.task;

import com.shiftwork.api.ApiException;
import com.shiftwork.domain.AgentSettings;
import com.shiftwork.domain.TaskCreationMode;
import com.shiftwork.security.CapabilityTokenService;
import com.shiftwork.tool.tasks.ShiftworkTaskToolCatalog;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;

class TaskPhase3UnitTest {

	@Test
	void legacyPermissionsDeserializeAndSyncCleanly() throws Exception {
		JsonMapper mapper = JsonMapper.builder().build();
		String legacyJson = """
			{
			  "canPublishDocs": true,
			  "canEditDocs": true,
			  "canCreateTasks": false,
			  "canAssignTasksWithinCompany": false,
			  "canWebSearch": false,
			  "requireApprovalForExternalSend": true,
			  "requireApprovalForDocPublish": false,
			  "allowedEgressDomains": []
			}
			""";
		AgentSettings.Permissions parsed = mapper.readValue(legacyJson, AgentSettings.Permissions.class);
		assertEquals(TaskCreationMode.DISABLED, parsed.taskCreationMode());
		assertFalse(parsed.canCreateTasks());
		assertFalse(parsed.canAssignToAgents());
		assertFalse(parsed.canAssignTasksWithinCompany());
		assertFalse(parsed.canAssignToHumans());
		assertEquals(2, parsed.maxAgentHierarchyDepth());
		assertNotNull(parsed.allowedAssigneeAgentIds());
		assertNotNull(parsed.allowedTaskTypes());
	}

	@Test
	void agentSettingsInputNormalizesTaskAllowancesAndNullables() {
		JsonMapper json = JsonMapper.builder().build();
		AgentSettings base = AgentSettings.defaults("Planner", "Lead");
		ObjectMapper raw = new ObjectMapper();
		ObjectNode patch = (ObjectNode) raw.readTree("""
			{
			  "permissions": {
			    "taskCreationMode": "PROPOSE_APPROVAL",
			    "canAssignToHumans": true,
			    "maxTasksPerRun": null,
			    "maxTasksPerHour": 50,
			    "maxAgentHierarchyDepth": 3
			  }
			}
			""");
		var inputClass = com.shiftwork.agent.AgentSettingsInputHelper.create(json);
		AgentSettings updated = com.shiftwork.agent.AgentSettingsInputHelper.apply(inputClass, base, patch);
		assertEquals(TaskCreationMode.PROPOSE_APPROVAL, updated.permissions().taskCreationMode());
		assertTrue(updated.permissions().canCreateTasks());
		assertTrue(updated.permissions().canAssignToHumans());
		assertNull(updated.permissions().maxTasksPerRun());
		assertEquals(50, updated.permissions().maxTasksPerHour());
		assertEquals(3, updated.permissions().maxAgentHierarchyDepth());

		ObjectNode restoreLimit = (ObjectNode) raw.readTree("""
			{
			  "permissions": {
			    "maxTasksPerRun": 7,
			    "canAssignToAgents": false
			  }
			}
			""");
		AgentSettings updated2 = com.shiftwork.agent.AgentSettingsInputHelper.apply(inputClass, updated, restoreLimit);
		assertEquals(7, updated2.permissions().maxTasksPerRun());
		assertFalse(updated2.permissions().canAssignToAgents());
		assertFalse(updated2.permissions().canAssignTasksWithinCompany());
	}

	@Test
	void capabilityTokenServiceVerifiesAgentRunTokensAndRejectsCompanyMismatch() throws Exception {
		byte[] key = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
		Constructor<CapabilityTokenService> ctor = CapabilityTokenService.class
			.getDeclaredConstructor(byte[].class, JsonMapper.class);
		ctor.setAccessible(true);
		CapabilityTokenService tokens = ctor.newInstance(key, JsonMapper.builder().build());

		UUID runId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID otherCompanyId = UUID.randomUUID();
		UUID ownerId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();

		String token = tokens.mint(runId, companyId, ownerId, agentId, 1, List.of());
		var verified = tokens.verifyAgentRunToken(token, companyId);
		assertEquals(runId, verified.runId());
		assertEquals(companyId, verified.companyId());
		assertEquals(agentId, verified.agentId());

		ApiException crossCompany = assertThrows(ApiException.class,
			() -> tokens.verifyAgentRunToken(token, otherCompanyId));
		assertEquals(HttpStatus.FORBIDDEN, crossCompany.status());
		assertEquals("TOOL_ACCESS_DENIED", crossCompany.code());

		tokens.evictAgent(agentId, 2);
		ApiException revoked = assertThrows(ApiException.class,
			() -> tokens.verifyAgentRunToken(token, companyId));
		assertEquals(HttpStatus.FORBIDDEN, revoked.status());
	}

	@Test
	void taskToolCatalogIncludesAllSevenPhase3ToolsWithValidSchemas() {
		var specs = ShiftworkTaskToolCatalog.all();
		Set<String> names = specs.stream().map(ShiftworkTaskToolCatalog.TaskToolSpec::name).collect(java.util.stream.Collectors.toSet());
		assertTrue(names.containsAll(Set.of(
			"tasks_list_ready",
			"task_get_context",
			"task_create",
			"task_update",
			"task_comment",
			"task_ask_clarification",
			"task_link_relation"
		)));
		assertTrue(names.containsAll(Set.of(
			"task_link_work_product",
			"task_submit_review"
		)));
		for (var spec : specs) {
			var schema = spec.toMcpInputSchema();
			assertEquals("object", schema.get("type"));
			assertTrue(schema.containsKey("properties"));
		}
	}
}
