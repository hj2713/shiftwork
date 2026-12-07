package com.shiftwork.run;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import tools.jackson.databind.json.JsonMapper;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.VerificationRepository;
import com.shiftwork.database.repository.VerificationRepository.ArtifactRecord;
import com.shiftwork.domain.TaskRun;
import com.shiftwork.domain.VerificationModels.CriterionEvaluationResult;
import com.shiftwork.domain.VerificationModels.EvaluationFinding;
import com.shiftwork.domain.VerificationModels.FrozenSprintContract;
import com.shiftwork.domain.VerificationModels.RunEvaluationRound;
import com.shiftwork.domain.VerificationModels.RunVerificationRecord;
import com.shiftwork.domain.VerificationModels.RunVerificationSummary;
import com.shiftwork.domain.VerificationModels.SprintCriterion;
import com.shiftwork.domain.VerificationModels.VerificationLifecycleStatus;
import com.shiftwork.domain.VerificationModels.ViewportCheckResult;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.storage.StorageService;
import com.shiftwork.task.TaskService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists headless browser verification results ({@code verify_web_preview}),
 * freezes per-run Sprint Contracts, and manages fresh-context Evaluator round records.
 */
@Service
public class RunVerificationService {

	public record IncomingScreenshot(
		String route,
		String viewport,
		String contentType,
		String base64
	) {}

	public record IncomingWebPreviewResult(
		String status,
		String entryPath,
		List<String> routes,
		List<ViewportCheckResult> checks,
		Integer consoleErrorCount,
		Integer pageErrorCount,
		Integer failedAssetCount,
		Integer brokenImageCount,
		Integer overflowCount,
		String summary,
		List<IncomingScreenshot> screenshots
	) {}

	public record ArtifactPayload(
		String contentType,
		byte[] bytes
	) {}

	private static final int MAX_SCREENSHOT_BYTES = 8 * 1024 * 1024;

	private final VerificationRepository verifications;
	private final ObjectProvider<RunService> runServiceProvider;
	private final StorageService storage;
	private final CompanyService companies;
	private final ObjectProvider<TaskService> taskServiceProvider;
	private final OutputRedactor redactor;
	private final JsonMapper json;

	public RunVerificationService(
		VerificationRepository verifications,
		ObjectProvider<RunService> runServiceProvider,
		StorageService storage,
		CompanyService companies,
		ObjectProvider<TaskService> taskServiceProvider,
		OutputRedactor redactor,
		JsonMapper json
	) {
		this.verifications = verifications;
		this.runServiceProvider = runServiceProvider;
		this.storage = storage;
		this.companies = companies;
		this.taskServiceProvider = taskServiceProvider;
		this.redactor = redactor;
		this.json = json;
	}

	@Transactional
	public FrozenSprintContract ensureFrozenContractForRun(UUID companyId, UUID runId) {
		Optional<FrozenSprintContract> existing = verifications.findContractByRun(companyId, runId);
		if (existing.isPresent()) {
			return existing.get();
		}
		TaskRun run = runServiceProvider.getObject().findRuntimeRun(companyId, runId).orElseThrow(ApiException::notFound);
		List<SprintCriterion> criteria = new ArrayList<>();
		int contractVersion = 1;
		if (run.taskId() != null) {
			TaskService tasks = taskServiceProvider.getIfAvailable();
			if (tasks != null) {
				try {
					Detail task = tasks.runtimeTask(companyId, run.taskId(), null);
					contractVersion = Math.max(1, task.summary().contractVersion());
					String acceptance = task.acceptanceCriteria();
					if (!TextUtils.isBlank(acceptance)) {
						String[] lines = acceptance.split("\\r?\\n");
						int idx = 1;
						for (String rawLine : lines) {
							String clean = rawLine.replaceFirst("^\\s*[-*•\\d.)]+\\s*", "").strip();
							if (!clean.isEmpty()) {
								criteria.add(new SprintCriterion(
									"CRIT-" + String.format("%02d", idx++),
									TextUtils.truncate(clean, 140),
									clean,
									"FUNCTIONAL",
									true
								));
							}
						}
					}
					if (criteria.isEmpty() && !TextUtils.isBlank(task.summary().title())) {
						criteria.add(new SprintCriterion(
							"CRIT-01",
							TextUtils.truncate(task.summary().title().strip(), 140),
							TextUtils.defaultIfBlank(task.description(), task.summary().title()).strip(),
							"FUNCTIONAL",
							true
						));
					}
				} catch (RuntimeException ignored) {
					// Fallback to default criteria if task lookup is unavailable
				}
			}
		}
		if (criteria.isEmpty()) {
			criteria.add(new SprintCriterion(
				"CRIT-01",
				"Deliverable fulfills prompt requirements cleanly",
				"Verify the generated deliverable matches the requested functionality and content.",
				"FUNCTIONAL",
				true
			));
		}
		criteria.add(new SprintCriterion(
			"CRIT-WEB-01",
			"Zero console or uncaught runtime errors",
			"Headless browser verification reports zero console errors and zero uncaught page exceptions.",
			"BROWSER_RUNTIME",
			true
		));
		criteria.add(new SprintCriterion(
			"CRIT-WEB-02",
			"Zero broken images or failed network assets",
			"All stylesheets, scripts, and images load cleanly with HTTP < 400 and naturalWidth > 0.",
			"BROWSER_ASSETS",
			true
		));
		criteria.add(new SprintCriterion(
			"CRIT-WEB-03",
			"Responsive desktop (1440x900) and mobile (390x844) layout",
			"No horizontal overflow on desktop or mobile viewports.",
			"RESPONSIVE_LAYOUT",
			true
		));

		String canonical = json.writeValueAsString(criteria);
		String hash = sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
		UUID effectiveTaskId = run.taskId() != null ? run.taskId() : runId;
		return verifications.insertOrGetContract(companyId, effectiveTaskId, runId, contractVersion, hash, criteria);
	}

	@Transactional
	public RunVerificationRecord recordWebPreviewVerification(
		UUID companyId,
		UUID runId,
		IncomingWebPreviewResult input
	) {
		TaskRun run = runServiceProvider.getObject().findRuntimeRun(companyId, runId).orElseThrow(ApiException::notFound);
		UUID verificationId = UUID.randomUUID();
		VerificationLifecycleStatus status = parseLifecycleStatus(input == null ? null : input.status(), VerificationLifecycleStatus.FAILED);
		String entryPath = TextUtils.defaultIfBlank(input == null ? null : input.entryPath(), "index.html");
		List<String> routes = input == null || input.routes() == null || input.routes().isEmpty()
			? List.of("/")
			: input.routes();

		record PendingArtifact(UUID id, String route, String viewport, String contentType, String storageKey, byte[] bytes, String sha256) {}
		Map<String, PendingArtifact> pendingByRouteViewport = new LinkedHashMap<>();
		if (input != null && input.screenshots() != null) {
			for (IncomingScreenshot shot : input.screenshots()) {
				if (shot == null || TextUtils.isBlank(shot.base64())) {
					continue;
				}
				byte[] decoded;
				try {
					decoded = Base64.getDecoder().decode(shot.base64().strip());
				} catch (IllegalArgumentException ex) {
					continue;
				}
				if (decoded.length == 0 || decoded.length > MAX_SCREENSHOT_BYTES) {
					continue;
				}
				UUID artifactId = UUID.randomUUID();
				String route = TextUtils.defaultIfBlank(shot.route(), "/");
				String viewport = TextUtils.defaultIfBlank(shot.viewport(), "desktop").toLowerCase(Locale.ROOT);
				String contentType = "image/png";
				String storageKey = "companies/" + companyId + "/runs/" + runId
					+ "/verifications/" + verificationId + "/" + artifactId + ".png";
				storage.put(storageKey, new ByteArrayInputStream(decoded));
				pendingByRouteViewport.put(route + "|" + viewport,
					new PendingArtifact(artifactId, route, viewport, contentType, storageKey, decoded, sha256Hex(decoded)));
			}
		}

		List<ViewportCheckResult> enrichedChecks = new ArrayList<>();
		if (input != null && input.checks() != null) {
			for (ViewportCheckResult c : input.checks()) {
				if (c == null) continue;
				String key = TextUtils.defaultIfBlank(c.route(), "/") + "|"
					+ TextUtils.defaultIfBlank(c.viewport(), "desktop").toLowerCase(Locale.ROOT);
				PendingArtifact art = pendingByRouteViewport.get(key);
				UUID artId = art != null ? art.id() : c.screenshotArtifactId();
				String artUrl = artId != null
					? "/api/companies/" + companyId + "/runs/" + runId + "/verification/artifacts/" + artId
					: c.screenshotUrl();
				enrichedChecks.add(new ViewportCheckResult(
					TextUtils.defaultIfBlank(c.route(), "/"),
					TextUtils.defaultIfBlank(c.viewport(), "desktop"),
					c.width(),
					c.height(),
					c.httpStatus(),
					c.passed(),
					c.consoleErrorCount(),
					c.pageErrorCount(),
					c.failedAssetCount(),
					c.brokenImageCount(),
					c.horizontalOverflow(),
					c.scrollWidth(),
					c.innerWidth(),
					sanitizeList(c.consoleErrors()),
					sanitizeList(c.pageErrors()),
					sanitizeList(c.failedAssets()),
					artId,
					artUrl
				));
			}
		}

		int consoleCount = input != null && input.consoleErrorCount() != null ? Math.max(0, input.consoleErrorCount())
			: enrichedChecks.stream().mapToInt(ViewportCheckResult::consoleErrorCount).sum();
		int pageCount = input != null && input.pageErrorCount() != null ? Math.max(0, input.pageErrorCount())
			: enrichedChecks.stream().mapToInt(ViewportCheckResult::pageErrorCount).sum();
		int assetCount = input != null && input.failedAssetCount() != null ? Math.max(0, input.failedAssetCount())
			: enrichedChecks.stream().mapToInt(ViewportCheckResult::failedAssetCount).sum();
		int brokenImgCount = input != null && input.brokenImageCount() != null ? Math.max(0, input.brokenImageCount())
			: enrichedChecks.stream().mapToInt(ViewportCheckResult::brokenImageCount).sum();
		int overflowCount = input != null && input.overflowCount() != null ? Math.max(0, input.overflowCount())
			: (int) enrichedChecks.stream().filter(ViewportCheckResult::horizontalOverflow).count();

		String summary = redactor.redact(TextUtils.defaultIfBlank(
			input == null ? null : input.summary(),
			status == VerificationLifecycleStatus.PASSED ? "Web preview verification passed." : "Web preview verification failed."));

		verifications.insertVerification(
			verificationId,
			companyId,
			runId,
			run.taskId(),
			"verify_web_preview",
			status,
			entryPath,
			routes,
			enrichedChecks,
			consoleCount,
			pageCount,
			assetCount,
			brokenImgCount,
			overflowCount,
			summary,
			Instant.now()
		);
		for (PendingArtifact art : pendingByRouteViewport.values()) {
			verifications.insertArtifact(
				art.id(), companyId, runId, verificationId, art.route(), art.viewport(),
				art.contentType(), art.storageKey(), art.bytes().length, art.sha256()
			);
		}
		verifications.updateRunVerificationStatus(companyId, runId, status);
		return verifications.findLatestVerification(companyId, runId).orElseThrow();
	}

	@Transactional
	public RunEvaluationRound recordEvaluationRound(
		UUID companyId,
		UUID runId,
		UUID contractId,
		int roundNumber,
		VerificationLifecycleStatus status,
		String evaluatorSessionId,
		String evaluatorEngineId,
		List<CriterionEvaluationResult> criteriaResults,
		List<EvaluationFinding> findings,
		String summary
	) {
		TaskRun run = runServiceProvider.getObject().findRuntimeRun(companyId, runId).orElseThrow(ApiException::notFound);
		if (!TextUtils.isBlank(run.acpSessionId()) && run.acpSessionId().equals(evaluatorSessionId)) {
			throw new IllegalStateException("Evaluator session must be fresh and distinct from builder session");
		}
		Instant completedAt = (status == VerificationLifecycleStatus.PASSED || status == VerificationLifecycleStatus.FAILED)
			? Instant.now()
			: null;
		RunEvaluationRound round = verifications.upsertEvaluationRound(
			null,
			companyId,
			runId,
			run.taskId(),
			contractId,
			roundNumber,
			status,
			evaluatorSessionId,
			evaluatorEngineId,
			criteriaResults,
			findings,
			redactor.redact(TextUtils.defaultIfBlank(summary, "")),
			completedAt
		);
		verifications.updateRunEvaluationStatus(companyId, runId, status, roundNumber);
		return round;
	}

	public RunVerificationSummary getSummary(AuthenticatedUser user, UUID companyId, UUID runId) {
		companies.requireOwner(user, companyId);
		return getSummaryRuntime(companyId, runId);
	}

	public RunVerificationSummary getSummaryRuntime(UUID companyId, UUID runId) {
		TaskRun run = runServiceProvider.getObject().findRuntimeRun(companyId, runId).orElseThrow(ApiException::notFound);
		Optional<RunVerificationRecord> latestVerification = verifications.findLatestVerification(companyId, runId);
		Optional<FrozenSprintContract> contract = verifications.findContractByRun(companyId, runId);
		List<RunEvaluationRound> rounds = verifications.listEvaluationsByRun(companyId, runId);

		VerificationLifecycleStatus vStatus = latestVerification.map(RunVerificationRecord::status)
			.orElse(VerificationLifecycleStatus.NONE);
		VerificationLifecycleStatus eStatus = rounds.isEmpty()
			? VerificationLifecycleStatus.NONE
			: rounds.get(rounds.size() - 1).status();
		boolean verifiedInBrowser = vStatus == VerificationLifecycleStatus.PASSED
			&& (eStatus == VerificationLifecycleStatus.NONE || eStatus == VerificationLifecycleStatus.PASSED);

		return new RunVerificationSummary(
			companyId,
			runId,
			run.taskId(),
			vStatus,
			eStatus,
			rounds.size(),
			verifiedInBrowser,
			latestVerification.orElse(null),
			contract.orElse(null),
			rounds
		);
	}

	public ArtifactPayload loadArtifact(AuthenticatedUser user, UUID companyId, UUID runId, UUID artifactId) {
		companies.requireOwner(user, companyId);
		return loadArtifactRuntime(companyId, runId, artifactId);
	}

	public ArtifactPayload loadArtifactRuntime(UUID companyId, UUID runId, UUID artifactId) {
		ArtifactRecord rec = verifications.findArtifactById(companyId, runId, artifactId)
			.orElseThrow(ApiException::notFound);
		try (InputStream in = storage.get(rec.storageKey()).orElseThrow(ApiException::notFound)) {
			return new ArtifactPayload(rec.contentType(), in.readAllBytes());
		} catch (IOException ex) {
			throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "ARTIFACT_READ_FAILED", "Failed to read verification artifact");
		}
	}

	private List<String> sanitizeList(List<String> values) {
		if (values == null || values.isEmpty()) return List.of();
		return values.stream()
			.filter(v -> !TextUtils.isBlank(v))
			.map(redactor::redact)
			.limit(20)
			.toList();
	}

	private static VerificationLifecycleStatus parseLifecycleStatus(String raw, VerificationLifecycleStatus fallback) {
		if (TextUtils.isBlank(raw)) return fallback;
		try {
			return VerificationLifecycleStatus.valueOf(raw.strip().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException ex) {
			return fallback;
		}
	}

	private static String sha256Hex(byte[] bytes) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(md.digest(bytes));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
