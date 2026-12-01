package com.shiftwork.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record AgentSettings(String name, String jobTitle, Role roleType, String description, AgentStatus status,
	String characterVersion, String paletteId, ProviderKind provider, ConnectionAuthKind preferredAuthKind,
	UUID connectionOverrideId, boolean useResponsibleUserDefault, UUID runnerId, String modelId,
	ThinkingEffort thinkingEffort, int timeoutSec, int graceSec, Permissions permissions, Heartbeat heartbeat,
	String engineId) {

	public AgentSettings(String name, String jobTitle, Role roleType, String description, AgentStatus status,
		String characterVersion, String paletteId, ProviderKind provider, ConnectionAuthKind preferredAuthKind,
		UUID connectionOverrideId, boolean useResponsibleUserDefault, UUID runnerId, String modelId,
		ThinkingEffort thinkingEffort, int timeoutSec, int graceSec, Permissions permissions, Heartbeat heartbeat) {
		this(name, jobTitle, roleType, description, status, characterVersion, paletteId, provider, preferredAuthKind,
			connectionOverrideId, useResponsibleUserDefault, runnerId, modelId, thinkingEffort, timeoutSec, graceSec,
			permissions, heartbeat, null);
	}

	public enum Role { GENERAL, LEAD, RESEARCHER, ENGINEER, WRITER, OPS, CUSTOM }

	public record Permissions(
		boolean canPublishDocs,
		boolean canEditDocs,
		boolean canCreateTasks,
		boolean canAssignTasksWithinCompany,
		boolean canWebSearch,
		boolean requireApprovalForExternalSend,
		boolean requireApprovalForDocPublish,
		List<String> allowedEgressDomains,
		TaskCreationMode taskCreationMode,
		Boolean canAssignToAgents,
		Boolean canAssignToHumans,
		Integer maxTasksPerRun,
		Integer maxTasksPerHour,
		Integer maxAgentHierarchyDepth,
		List<UUID> allowedAssigneeAgentIds,
		List<String> allowedTaskTypes
	) {
		public Permissions(boolean canPublishDocs, boolean canEditDocs, boolean canCreateTasks,
			boolean canAssignTasksWithinCompany, boolean canWebSearch, boolean requireApprovalForExternalSend,
			boolean requireApprovalForDocPublish, List<String> allowedEgressDomains) {
			this(canPublishDocs, canEditDocs, canCreateTasks, canAssignTasksWithinCompany, canWebSearch,
				requireApprovalForExternalSend, requireApprovalForDocPublish, allowedEgressDomains,
				canCreateTasks ? TaskCreationMode.DIRECT : TaskCreationMode.DISABLED,
				canAssignTasksWithinCompany, Boolean.FALSE, 5, 20, 2, List.of(), List.of());
		}

		public Permissions {
			allowedEgressDomains = allowedEgressDomains == null ? List.of() : List.copyOf(allowedEgressDomains);
			taskCreationMode = taskCreationMode != null
				? taskCreationMode
				: (canCreateTasks ? TaskCreationMode.DIRECT : TaskCreationMode.DISABLED);
			canCreateTasks = taskCreationMode != TaskCreationMode.DISABLED;
			canAssignToAgents = canAssignToAgents != null ? canAssignToAgents : canAssignTasksWithinCompany;
			canAssignTasksWithinCompany = Boolean.TRUE.equals(canAssignToAgents);
			canAssignToHumans = canAssignToHumans != null ? canAssignToHumans : Boolean.FALSE;
			if (maxTasksPerRun != null && (maxTasksPerRun < 1 || maxTasksPerRun > 100)) {
				throw new IllegalArgumentException("maxTasksPerRun must be between 1 and 100");
			}
			if (maxTasksPerHour != null && (maxTasksPerHour < 1 || maxTasksPerHour > 500)) {
				throw new IllegalArgumentException("maxTasksPerHour must be between 1 and 500");
			}
			maxAgentHierarchyDepth = maxAgentHierarchyDepth == null ? 2 : maxAgentHierarchyDepth;
			if (maxAgentHierarchyDepth < 1 || maxAgentHierarchyDepth > 5) {
				throw new IllegalArgumentException("maxAgentHierarchyDepth must be between 1 and 5");
			}
			allowedAssigneeAgentIds = allowedAssigneeAgentIds == null ? List.of() : List.copyOf(allowedAssigneeAgentIds);
			allowedTaskTypes = allowedTaskTypes == null ? List.of()
				: allowedTaskTypes.stream().filter(Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty()).toList();
		}
	}

	public record Heartbeat(boolean enabled, int intervalSec, int cooldownSec, boolean wakeOnDemand,
		int maxConcurrentRuns, boolean skipWhenNoActionableWork, String timezone, String shiftStartLocal, String shiftEndLocal) {
		public Heartbeat {
			range(intervalSec, 30, 86400);
			range(cooldownSec, 0, 3600);
			range(maxConcurrentRuns, 1, 20);
			timezone = timezone == null || timezone.isBlank() ? null : timezone.strip();
			shiftStartLocal = shiftStartLocal == null || shiftStartLocal.isBlank() ? null : shiftStartLocal.strip();
			shiftEndLocal = shiftEndLocal == null || shiftEndLocal.isBlank() ? null : shiftEndLocal.strip();
			WorkingHoursPolicy.validate(timezone, shiftStartLocal, shiftEndLocal);
		}
	}

	public static AgentSettings defaults(String name, String jobTitle) {
		return new AgentSettings(name, jobTitle, Role.GENERAL, null, AgentStatus.ACTIVE, "cap-v1", "tangerine-cobalt",
			ProviderKind.OPENAI, null, null, true, null, "gpt-5-codex", ThinkingEffort.AUTO, 300, 15,
			new Permissions(true, true, true, true, false, true, false, List.of(),
				TaskCreationMode.DIRECT, true, false, 5, 20, 2, List.of(), List.of()),
			new Heartbeat(false, 300, 10, true, 1, true, null, null, null), null);
	}

	public AgentSettings {
		name = required(name, 120);
		jobTitle = required(jobTitle, 120);
		characterVersion = required(characterVersion, 32);
		paletteId = required(paletteId, 40);
		if (description != null) text(description, 4000);
		if (modelId != null) text(modelId, 120);
		if (engineId != null) {
			text(engineId, 64);
			engineId = engineId.isBlank() ? null : engineId.strip();
		}
		Objects.requireNonNull(status);
		Objects.requireNonNull(roleType);
		Objects.requireNonNull(provider);
		Objects.requireNonNull(thinkingEffort);
		Objects.requireNonNull(permissions);
		Objects.requireNonNull(heartbeat);
		range(timeoutSec, 0, 3600);
		range(graceSec, 0, 120);
	}

	private static String required(String s, int max) {
		if (s == null || s.isBlank()) throw new IllegalArgumentException("Required text is empty");
		text(s, max);
		return s.strip();
	}

	private static void text(String s, int max) {
		if (s.length() > max || s.indexOf(0) >= 0) throw new IllegalArgumentException("Invalid text");
	}

	private static void range(int n, int min, int max) {
		if (n < min || n > max) throw new IllegalArgumentException("Value outside supported range");
	}
}
