package com.shiftwork.agent;

import com.shiftwork.api.ApiException;
import com.shiftwork.domain.AgentSettings;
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
	private static final Set<String> NULLABLE = Set.of("description","preferredAuthKind","connectionOverrideId","runnerId","modelId",
		"timezone","shiftStartLocal","shiftEndLocal");

	AgentSettingsInput(JsonMapper json) { this.json = json; }

	AgentSettings apply(AgentSettings existing, ObjectNode changes) {
		var tree = (ObjectNode) json.valueToTree(existing);
		merge(tree, changes);
		try {
			return json.treeToValue(tree, AgentSettings.class);
		} catch (JacksonException | IllegalArgumentException ex) {
			throw invalid();
		}
	}

	private void merge(ObjectNode target, ObjectNode changes) {
		for (var field : changes.properties()) {
			String key = field.getKey();
			JsonNode value = field.getValue();
			JsonNode previous = target.get(key);
			if (previous == null || (value.isNull() && !NULLABLE.contains(key))) throw invalid();
			if (previous instanceof ObjectNode nested) {
				if (!(value instanceof ObjectNode patch)) throw invalid();
				merge(nested,patch);
			} else {
				if (!value.isNull() && !sameType(previous,value)) throw invalid();
				target.set(key,value);
			}
		}
	}

	private boolean sameType(JsonNode previous, JsonNode value) {
		if (previous.isNull()) return value.isString();
		if (previous.isIntegralNumber()) return value.isIntegralNumber() && value.canConvertToInt();
		return previous.getNodeType() == value.getNodeType();
	}

	static ApiException invalid() {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid agent settings");
	}
}
