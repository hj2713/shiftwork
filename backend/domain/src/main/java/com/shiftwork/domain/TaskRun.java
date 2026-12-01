package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TaskRun(UUID id, String shortId, UUID companyId, UUID taskId, String taskIssueKey, UUID agentId,
	String agentName, RunTrigger trigger, RunStatus status, boolean cancelRequested, RunFailureKind failureKind, String failureMessage,
	String connectionLabel, String credentialOwnerLabel, String runnerName, Long durationMs, UsageRecord usage,
	String outputText, ManualPacket manualHandoffPacket, Instant startedAt, Instant finishedAt, Instant createdAt) {

	public TaskRun(UUID id, String shortId, UUID companyId, UUID taskId, String taskIssueKey, UUID agentId,
		String agentName, RunTrigger trigger, RunStatus status, RunFailureKind failureKind, String failureMessage,
		String connectionLabel, String credentialOwnerLabel, String runnerName, Long durationMs, UsageRecord usage,
		String outputText, ManualPacket manualHandoffPacket, Instant startedAt, Instant finishedAt, Instant createdAt) {
		this(id, shortId, companyId, taskId, taskIssueKey, agentId, agentName, trigger, status, false, failureKind,
			failureMessage, connectionLabel, credentialOwnerLabel, runnerName, durationMs, usage, outputText,
			manualHandoffPacket, startedAt, finishedAt, createdAt);
	}

	public record ManualPacket(UUID runId, UUID taskId, String issueKey, String agentName, String packetMarkdown,
		List<String> contextDocTitles, List<String> acceptanceChecklist, Instant createdAt) {}
}
