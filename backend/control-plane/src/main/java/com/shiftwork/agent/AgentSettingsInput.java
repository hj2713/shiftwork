package com.shiftwork.agent;

import com.shiftwork.api.ApiException;
import com.shiftwork.domain.AgentSettings;
import com.shiftwork.domain.TaskCreationMode;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
class AgentSettingsInput {
	private final JsonMapper json;
	private static final Set<String> NULLABLE = Set.of(
		"description", "preferredAuthKind", "connectionOverrideId", "runnerId", "modelId", "engineId",
		"timezone", "shiftStartLocal", "shiftEndLocal", "maxTasksPerRun", "maxTasksPerHour");

	AgentSettingsInput(JsonMapper json) { this.json = json; }

	AgentSettings apply(AgentSettings existing, ObjectNode changes) {
		var tree = (ObjectNode) json.valueToTree(existing);
		ObjectNode normalizedChanges = normalizePermissionsAliases(changes.deepCopy());
		merge(tree, normalizedChanges);
		try {
			return json.treeToValue(tree, AgentSettings.class);
		} catch (JacksonException | IllegalArgumentException ex) {
			throw invalid();
		}
	}

	private static ObjectNode normalizePermissionsAliases(ObjectNode changes) {
		JsonNode permsNode = changes.get("permissions");
		if (permsNode instanceof ObjectNode perms) {
			boolean hasMode = perms.has("taskCreationMode") && !perms.get("taskCreationMode").isNull();
			boolean hasLegacyCreate = perms.has("canCreateTasks") && !perms.get("canCreateTasks").isNull();
			if (hasMode && !hasLegacyCreate && perms.get("taskCreationMode").isString()) {
				try {
					TaskCreationMode mode = TaskCreationMode.valueOf(perms.get("taskCreationMode").asString());
					perms.put("canCreateTasks", mode != TaskCreationMode.DISABLED);
				} catch (IllegalArgumentException ignored) {
				}
			} else if (hasLegacyCreate && !hasMode && perms.get("canCreateTasks").isBoolean()) {
				perms.put("taskCreationMode",
					perms.get("canCreateTasks").asBoolean() ? TaskCreationMode.DIRECT.name() : TaskCreationMode.DISABLED.name());
			}

			boolean hasAssignAgents = perms.has("canAssignToAgents") && !perms.get("canAssignToAgents").isNull();
			boolean hasLegacyAssign = perms.has("canAssignTasksWithinCompany") && !perms.get("canAssignTasksWithinCompany").isNull();
			if (hasAssignAgents && !hasLegacyAssign && perms.get("canAssignToAgents").isBoolean()) {
				perms.put("canAssignTasksWithinCompany", perms.get("canAssignToAgents").asBoolean());
			} else if (hasLegacyAssign && !hasAssignAgents && perms.get("canAssignTasksWithinCompany").isBoolean()) {
				perms.put("canAssignToAgents", perms.get("canAssignTasksWithinCompany").asBoolean());
			}
		}
		return changes;
	}

	private void merge(ObjectNode target, ObjectNode changes) {
		for (var field : changes.properties()) {
			String key = field.getKey();
			JsonNode value = field.getValue();
			JsonNode previous = target.get(key);
			if (previous == null || (value.isNull() && !NULLABLE.contains(key))) throw invalid();
			if (previous instanceof ObjectNode nested) {
				if (!(value instanceof ObjectNode patch)) throw invalid();
				merge(nested, patch);
			} else {
				if (!value.isNull() && !sameType(previous, value)) throw invalid();
				target.set(key, value);
			}
		}
	}

	private boolean sameType(JsonNode previous, JsonNode value) {
		if (previous.isNull()) {
			return value.isString() || (value.isIntegralNumber() && value.canConvertToInt());
		}
		if (previous.isIntegralNumber()) return value.isIntegralNumber() && value.canConvertToInt();
		return previous.getNodeType() == value.getNodeType();
	}

	static ApiException invalid() {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid agent settings");
	}
}
