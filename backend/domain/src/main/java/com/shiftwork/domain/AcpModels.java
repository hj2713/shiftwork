package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Domain models for Universal ACP runtimes, normalized execution steps, and the Large-Output Spill-Store.
 */
public final class AcpModels {

	private AcpModels() {}

	public enum RuntimePhase {
		CONNECTING,
		THINKING,
		PLANNING,
		EDITING,
		RUNNING_COMMAND,
		CALLING_TOOL,
		AWAITING_APPROVAL,
		RESUMING,
		COMPLETED
	}

	public enum StepStatus {
		PENDING,
		IN_PROGRESS,
		COMPLETED,
		FAILED,
		AWAITING_APPROVAL
	}

	public enum SpillStreamKind {
		stdout,
		stderr,
		combined,
		tool_output
	}

	public record RuntimeEngineDescriptor(
		String engineId,
		String displayName,
		ProviderKind provider,
		List<ConnectionAuthKind> supportedAuthKinds,
		boolean availableOnServer,
		boolean requiresLocalRunner,
		boolean supportsSessionResume,
		boolean experimental
	) {
		public RuntimeEngineDescriptor {
			supportedAuthKinds = supportedAuthKinds == null ? List.of() : List.copyOf(supportedAuthKinds);
		}
	}

	public record RunSpillSummary(
		UUID spillId,
		UUID runId,
		UUID companyId,
		String streamKind,
		long byteSize,
		int lineCount,
		String sha256,
		String previewText,
		String stepId,
		String toolName,
		Instant createdAt,
		Instant expiresAt
	) {}

	public record RunSpillPage(
		UUID spillId,
		UUID runId,
		UUID companyId,
		String streamKind,
		long byteSize,
		int lineCount,
		String sha256,
		String encoding,
		long startOffset,
		long endOffset,
		String nextCursor,
		boolean hasMore,
		String content,
		List<String> matches
	) {
		public RunSpillPage {
			matches = matches == null ? List.of() : List.copyOf(matches);
		}
	}
}
