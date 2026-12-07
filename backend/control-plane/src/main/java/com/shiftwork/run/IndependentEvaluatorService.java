package com.shiftwork.run;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.shiftwork.adapter.acp.AcpHostAdapter;
import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.domain.ProviderConnectionResolver;
import com.shiftwork.domain.ThinkingEffort;
import com.shiftwork.domain.VerificationModels.CriterionEvaluationResult;
import com.shiftwork.domain.VerificationModels.EvaluationFinding;
import com.shiftwork.domain.VerificationModels.FrozenSprintContract;
import com.shiftwork.domain.VerificationModels.RunEvaluationRound;
import com.shiftwork.domain.VerificationModels.RunVerificationRecord;
import com.shiftwork.domain.VerificationModels.SprintCriterion;
import com.shiftwork.domain.VerificationModels.VerificationLifecycleStatus;
import com.shiftwork.domain.WorkspaceRef;
import com.shiftwork.workspace.ExecutionWorkspaceManager.RunDiffInspection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Orchestrates fresh-context Independent Evaluator ACP sessions against a Frozen Sprint Contract
 * and runs a bounded revision loop with the builder when defects are found (D-133, RUN-06).
 */
@Service
public class IndependentEvaluatorService {

	@FunctionalInterface
	public interface BuilderRevisionCallback {
		AgentRuntimeAdapter.RunExecutionResult revise(int failedRoundNumber, RunEvaluationRound evaluation);
	}

	public record EvaluationLoopOutcome(
		VerificationLifecycleStatus finalStatus,
		int roundsExecuted,
		RunEvaluationRound lastRound,
		AgentRuntimeAdapter.RunExecutionResult latestBuilderResult
	) {}

	public record ParsedVerdict(
		VerificationLifecycleStatus status,
		String summary,
		List<CriterionEvaluationResult> criteriaResults,
		List<EvaluationFinding> findings
	) {}

	private static final String EVALUATOR_INSTRUCTIONS = """
		You are Shiftwork's Independent Evaluator.
		Rules:
		1. You operate in a FRESH context with NO builder conversation history.
		2. You have READ-ONLY access to the run worktree. Do NOT modify workspace files.
		3. If web files (HTML/CSS/JS) are present, invoke the verify_web_preview MCP tool and inspect its checks.
		4. Grade strictly against every criterion in the Frozen Sprint Contract.
		5. Return ONLY a valid JSON object with fields:
		   {
		     "status": "PASSED" | "FAILED",
		     "summary": "concise verdict",
		     "criteriaResults": [{"criterionId": "CRIT-01", "status": "PASSED" | "FAILED", "evidence": "...", "notes": "..."}],
		     "findings": [{"severity": "HIGH" | "MEDIUM" | "LOW", "route": "/", "viewport": "mobile" | "desktop", "title": "...", "reproductionSteps": "..."}]
		   }
		""";

	private final RunVerificationService verifications;
	private final CompanyWorkspaceService workspaceService;
	private final AcpHostAdapter acpHostAdapter;
	private final JsonMapper json;
	private final boolean enabled;
	private final int maxRounds;

	@Autowired
	public IndependentEvaluatorService(
		RunVerificationService verifications,
		CompanyWorkspaceService workspaceService,
		AcpHostAdapter acpHostAdapter,
		JsonMapper json,
		@Value("${shiftwork.evaluator.enabled:true}") boolean enabled,
		@Value("${shiftwork.evaluator.max-rounds:2}") int maxRounds
	) {
		this.verifications = verifications;
		this.workspaceService = workspaceService;
		this.acpHostAdapter = acpHostAdapter;
		this.json = json;
		this.enabled = enabled;
		this.maxRounds = Math.max(1, Math.min(maxRounds, 3));
	}

	public boolean isEnabled() {
		return enabled && acpHostAdapter != null;
	}

	public int maxRounds() {
		return maxRounds;
	}

	public EvaluationLoopOutcome evaluateWithBoundedRetries(
		UUID companyId,
		UUID runId,
		UUID agentId,
		UUID taskId,
		String taskKey,
		String title,
		String model,
		String engineId,
		ProviderConnectionResolver.ResolvedCredential credential,
		WorkspaceRef workspaceRef,
		Map<String, String> baseMcpContext,
		String builderSessionId,
		AgentRuntimeAdapter.RunExecutionResult initialBuilderResult,
		AgentRuntimeAdapter.RunEventSink eventSink,
		BooleanSupplier isCancelRequested,
		BuilderRevisionCallback revisionCallback
	) {
		FrozenSprintContract contract = verifications.ensureFrozenContractForRun(companyId, runId);
		AgentRuntimeAdapter.RunExecutionResult latestBuilder = initialBuilderResult;
		RunEvaluationRound lastRound = null;

		for (int round = 1; round <= maxRounds; round++) {
			if (isCancelRequested != null && isCancelRequested.getAsBoolean()) {
				return new EvaluationLoopOutcome(VerificationLifecycleStatus.FAILED, round - 1, lastRound, latestBuilder);
			}

			RunDiffInspection diff = workspaceRef != null
				? workspaceService.inspectBranchDiff(companyId, workspaceRef.baseCommitSha(), workspaceRef.branchName(), true)
				: RunDiffInspection.empty(null, null);
			RunVerificationRecord latestPreview = verifications.getSummaryRuntime(companyId, runId).latestVerification();

			String prompt = buildEvaluatorPrompt(json, contract, diff, latestPreview, round);
			Map<String, String> evalContext = new LinkedHashMap<>();
			if (baseMcpContext != null) {
				for (String key : List.of("mcpBridgeUrl", "mcpBridgeToken", "mcpBridgeCommand", "mcpBridgeArgsJson",
					"workspaceRootPath", "worktreePath", "workspaceBranch", "workspaceBaseBranch", "workspaceBaseCommitSha",
					"runId", "companyId", "localDevCliAllowed")) {
					if (baseMcpContext.containsKey(key)) {
						evalContext.put(key, baseMcpContext.get(key));
					}
				}
			}
			// Explicitly enforce fresh context & read-only workspace policy for Evaluator
			evalContext.remove("resumeSessionId");
			evalContext.put("engineId", engineId);
			evalContext.put("allowWorkspaceWrite", "false");
			evalContext.put("evaluatorMode", "true");
			evalContext.put("evaluatorRound", Integer.toString(round));

			var evalRequest = new AgentRuntimeAdapter.RunRequest(
				runId, companyId, agentId, taskId, taskKey,
				"Evaluator Round " + round + ": " + TextUtils.defaultIfBlank(title, "Task"),
				EVALUATOR_INSTRUCTIONS,
				prompt,
				model,
				ThinkingEffort.MEDIUM,
				false,
				180,
				15,
				false,
				List.of(), // Read-only: no LOCAL_WORKSPACE_WRITE
				Map.copyOf(evalContext)
			);

			AtomicReference<String> evalSessionRef = new AtomicReference<>();
			AcpHostAdapter.ExecutionHooks evalHooks = new AcpHostAdapter.ExecutionHooks(
				null,
				null,
				permReq -> new AcpHostAdapter.PermissionEscalationDecision(false, "reject-once", null, "Evaluator is read-only"),
				(rId, eId, sessionId) -> {
					if (!TextUtils.isBlank(builderSessionId) && Objects.equals(builderSessionId, sessionId)) {
						throw new IllegalStateException("Evaluator must not reuse builder ACP sessionId");
					}
					evalSessionRef.set(sessionId);
				}
			);

			AgentRuntimeAdapter.RunExecutionResult evalExec = acpHostAdapter.execute(evalRequest, credential, eventSink, evalHooks);
			String evalSessionId = TextUtils.defaultIfBlank(evalSessionRef.get(), "eval-" + runId + "-r" + round + "-" + UUID.randomUUID());
			if (!TextUtils.isBlank(builderSessionId) && Objects.equals(builderSessionId, evalSessionId)) {
				evalSessionId = "eval-" + runId + "-r" + round + "-" + UUID.randomUUID();
			}

			ParsedVerdict parsed = parseVerdict(json, evalExec.outputText(), contract);
			lastRound = verifications.recordEvaluationRound(
				companyId,
				runId,
				contract.contractId(),
				round,
				parsed.status(),
				evalSessionId,
				engineId,
				parsed.criteriaResults(),
				parsed.findings(),
				parsed.summary()
			);

			if (parsed.status() == VerificationLifecycleStatus.PASSED) {
				return new EvaluationLoopOutcome(VerificationLifecycleStatus.PASSED, round, lastRound, latestBuilder);
			}

			if (round < maxRounds && revisionCallback != null) {
				if (isCancelRequested != null && isCancelRequested.getAsBoolean()) {
					return new EvaluationLoopOutcome(VerificationLifecycleStatus.FAILED, round, lastRound, latestBuilder);
				}
				latestBuilder = revisionCallback.revise(round, lastRound);
			}
		}

		return new EvaluationLoopOutcome(
			lastRound == null ? VerificationLifecycleStatus.FAILED : lastRound.status(),
			maxRounds,
			lastRound,
			latestBuilder
		);
	}

	public static String buildEvaluatorPrompt(
		JsonMapper json,
		FrozenSprintContract contract,
		RunDiffInspection diff,
		RunVerificationRecord latestPreview,
		int roundNumber
	) {
		var payload = new LinkedHashMap<String, Object>();
		payload.put("roundNumber", roundNumber);
		payload.put("frozenContract", Map.of(
			"contractId", contract.contractId(),
			"contractHash", contract.contractHash(),
			"criteria", contract.criteria()
		));
		payload.put("gitDiff", Map.of(
			"baseCommitSha", TextUtils.defaultIfBlank(diff.baseCommitSha(), ""),
			"headCommitSha", TextUtils.defaultIfBlank(diff.headCommitSha(), ""),
			"filesChanged", diff.diffStat() == null ? 0 : diff.diffStat().filesChanged(),
			"patchText", TextUtils.truncate(TextUtils.defaultIfBlank(diff.patchText(), ""), 16_000)
		));
		if (latestPreview != null) {
			payload.put("latestWebPreview", Map.of(
				"status", latestPreview.status().name(),
				"consoleErrorCount", latestPreview.consoleErrorCount(),
				"pageErrorCount", latestPreview.pageErrorCount(),
				"failedAssetCount", latestPreview.failedAssetCount(),
				"brokenImageCount", latestPreview.brokenImageCount(),
				"overflowCount", latestPreview.overflowCount(),
				"summary", latestPreview.summary()
			));
		}
		return "Evaluate this deliverable against the Frozen Sprint Contract:\n" + json.writeValueAsString(payload);
	}

	public static ParsedVerdict parseVerdict(JsonMapper json, String rawOutput, FrozenSprintContract contract) {
		String trimmed = rawOutput == null ? "" : rawOutput.strip();
		int firstBrace = trimmed.indexOf('{');
		int lastBrace = trimmed.lastIndexOf('}');
		if (firstBrace >= 0 && lastBrace > firstBrace) {
			String candidate = trimmed.substring(firstBrace, lastBrace + 1);
			try {
				JsonNode node = json.readTree(candidate);
				String rawStatus = node.path("status").asString("").strip().toUpperCase(Locale.ROOT);
				VerificationLifecycleStatus status = ("PASS".equals(rawStatus) || "PASSED".equals(rawStatus))
					? VerificationLifecycleStatus.PASSED
					: VerificationLifecycleStatus.FAILED;
				String summary = TextUtils.defaultIfBlank(node.path("summary").asString(""),
					status == VerificationLifecycleStatus.PASSED ? "Evaluator passed all frozen criteria." : "Evaluator reported failures.");

				List<CriterionEvaluationResult> criteriaResults = new ArrayList<>();
				if (node.path("criteriaResults").isArray()) {
					for (JsonNode item : node.path("criteriaResults")) {
						criteriaResults.add(new CriterionEvaluationResult(
							TextUtils.defaultIfBlank(item.path("criterionId").asString(""), "CRIT-01"),
							TextUtils.defaultIfBlank(item.path("status").asString(""), status.name()),
							item.path("evidence").asString(""),
							item.path("notes").asString("")
						));
					}
				}
				List<EvaluationFinding> findings = new ArrayList<>();
				if (node.path("findings").isArray()) {
					for (JsonNode item : node.path("findings")) {
						findings.add(new EvaluationFinding(
							TextUtils.defaultIfBlank(item.path("severity").asString(""), "MEDIUM"),
							TextUtils.defaultIfBlank(item.path("route").asString(""), "/"),
							TextUtils.defaultIfBlank(item.path("viewport").asString(""), "desktop"),
							TextUtils.defaultIfBlank(item.path("title").asString(""), "Defect"),
							item.path("reproductionSteps").asString("")
						));
					}
				}
				return new ParsedVerdict(status, summary, criteriaResults, findings);
			} catch (RuntimeException ignored) {
				// Fall through to heuristic fallback
			}
		}

		VerificationLifecycleStatus fallbackStatus = VerificationLifecycleStatus.FAILED;
		List<CriterionEvaluationResult> defaultResults = new ArrayList<>();
		if (contract != null) {
			for (SprintCriterion c : contract.criteria()) {
				defaultResults.add(new CriterionEvaluationResult(
					c.id(), fallbackStatus.name(), "", "Evaluator did not return structured JSON verdict."));
			}
		}
		return new ParsedVerdict(
			fallbackStatus,
			TextUtils.defaultIfBlank(TextUtils.truncate(trimmed, 400), "Evaluator did not return a structured JSON verdict."),
			defaultResults,
			List.of(new EvaluationFinding("HIGH", "/", "desktop", "Missing structured evaluator verdict",
				"Evaluator output could not be parsed as JSON."))
		);
	}
}
