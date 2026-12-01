package com.shiftwork.auth.agent;

import com.shiftwork.api.ApiException;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.domain.AgentProfile;
import com.shiftwork.domain.AgentSettings;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.RuntimeCapabilities;
import com.shiftwork.domain.WorkingHoursPolicy;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Default company-scoped {@link AgentAuthorizationPolicy}.
 */
@Component
public class DefaultAgentAuthorizationPolicy implements AgentAuthorizationPolicy {

	private final ConnectionService connections;

	public DefaultAgentAuthorizationPolicy(ConnectionService connections) {
		this.connections = connections;
	}

	@Override
	public void validateSettingsBindings(UUID ownerUserId, UUID companyId, AgentSettings settings) {
		if (settings.connectionOverrideId() != null
			&& connections.eligible(ownerUserId, companyId, settings.connectionOverrideId()).isEmpty()) {
			throw ApiException.invalid("INVALID_CONNECTION_OVERRIDE", "Connection unavailable for this agent");
		}
		if (settings.runnerId() != null && !connections.ownsRunner(settings.runnerId(), ownerUserId, companyId)) {
			throw ApiException.invalid("INVALID_RUNNER_BINDING", "Runner unavailable for this agent");
		}
		if (settings.preferredAuthKind() != null) {
			try {
				RuntimeCapabilities.forMode(settings.provider(), settings.preferredAuthKind());
			} catch (IllegalArgumentException ex) {
				throw ApiException.invalid("UNSUPPORTED_CONNECTION_MODE", "Unsupported provider and authentication mode");
			}
		}
		try {
			WorkingHoursPolicy.validate(
				settings.heartbeat().timezone(),
				settings.heartbeat().shiftStartLocal(),
				settings.heartbeat().shiftEndLocal());
		} catch (IllegalArgumentException ex) {
			throw ApiException.invalid("INVALID_WORKING_HOURS", ex.getMessage());
		}
		if (!settings.permissions().allowedEgressDomains().isEmpty()) {
			throw ApiException.invalid("UNSUPPORTED_SETTING", "Egress domains are unavailable");
		}
	}

	@Override
	public void ensureActiveForExecution(AgentProfile agent) {
		if (agent == null || agent.settings() == null || agent.settings().status() != AgentStatus.ACTIVE) {
			throw ApiException.conflict("AGENT_NOT_ACTIVE", "Only active agents can start runs");
		}
	}
}
