package com.shiftwork.agent;

import com.shiftwork.domain.AgentSettings;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Package-private test bridge to exercise {@link AgentSettingsInput} from {@code com.shiftwork.task} unit tests.
 */
public final class AgentSettingsInputHelper {

	private AgentSettingsInputHelper() {}

	public static AgentSettingsInput create(JsonMapper json) {
		return new AgentSettingsInput(json);
	}

	public static AgentSettings apply(AgentSettingsInput input, AgentSettings existing, ObjectNode patch) {
		return input.apply(existing, patch);
	}
}
