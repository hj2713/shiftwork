package com.shiftwork.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record AgentSettings(String name, String jobTitle, Role roleType, String description, AgentStatus status,
	String characterVersion, String paletteId, ProviderKind provider, ConnectionAuthKind preferredAuthKind,
	UUID connectionOverrideId, boolean useResponsibleUserDefault, UUID runnerId, String modelId,
	ThinkingEffort thinkingEffort, int timeoutSec, int graceSec, Permissions permissions, Heartbeat heartbeat) {

	public enum Role { GENERAL, LEAD, RESEARCHER, ENGINEER, WRITER, OPS, CUSTOM }

	public record Permissions(boolean canPublishDocs, boolean canEditDocs, boolean canCreateTasks,
		boolean canAssignTasksWithinCompany, boolean canWebSearch, boolean requireApprovalForExternalSend,
		boolean requireApprovalForDocPublish, List<String> allowedEgressDomains) {
		public Permissions { allowedEgressDomains = List.copyOf(allowedEgressDomains); }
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
			new Permissions(true,true,true,true,false,true,false,List.of()),
			new Heartbeat(false,300,10,true,1,true,null,null,null));
	}

	public AgentSettings {
		name = required(name, 120);
		jobTitle = required(jobTitle, 120);
		characterVersion = required(characterVersion, 32);
		paletteId = required(paletteId, 40);
		if (description != null) text(description, 4000);
		if (modelId != null) text(modelId, 120);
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
