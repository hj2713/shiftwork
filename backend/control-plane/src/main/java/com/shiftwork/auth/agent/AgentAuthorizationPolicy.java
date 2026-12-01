package com.shiftwork.auth.agent;

import com.shiftwork.domain.AgentProfile;
import com.shiftwork.domain.AgentSettings;
import com.shiftwork.domain.AgentStatus;
import java.util.UUID;

/**
 * Extensible authorization policy governing agent activation, connection bindings, and run eligibility.
 */
public interface AgentAuthorizationPolicy {

	void validateSettingsBindings(UUID ownerUserId, UUID companyId, AgentSettings settings);

	void ensureActiveForExecution(AgentProfile agent);

	default boolean isActive(AgentProfile agent) {
		return agent != null && agent.settings() != null && agent.settings().status() == AgentStatus.ACTIVE;
	}
}
