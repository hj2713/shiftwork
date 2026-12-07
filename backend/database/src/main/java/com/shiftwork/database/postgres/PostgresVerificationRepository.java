package com.shiftwork.database.postgres;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.shiftwork.database.repository.VerificationRepository;
import com.shiftwork.domain.VerificationModels.CriterionEvaluationResult;
import com.shiftwork.domain.VerificationModels.EvaluationFinding;
import com.shiftwork.domain.VerificationModels.FrozenSprintContract;
import com.shiftwork.domain.VerificationModels.RunEvaluationRound;
import com.shiftwork.domain.VerificationModels.RunVerificationRecord;
import com.shiftwork.domain.VerificationModels.SprintCriterion;
import com.shiftwork.domain.VerificationModels.VerificationLifecycleStatus;
import com.shiftwork.domain.VerificationModels.ViewportCheckResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;

@Repository
class PostgresVerificationRepository implements VerificationRepository {

	private static final TypeReference<List<SprintCriterion>> CRITERIA_LIST = new TypeReference<>() {};
	private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
	private static final TypeReference<List<ViewportCheckResult>> VIEWPORT_CHECKS_LIST = new TypeReference<>() {};
	private static final TypeReference<List<CriterionEvaluationResult>> CRITERION_RESULTS_LIST = new TypeReference<>() {};
	private static final TypeReference<List<EvaluationFinding>> FINDINGS_LIST = new TypeReference<>() {};

	private final DSLContext db;
	private final JsonMapper json;

	PostgresVerificationRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public FrozenSprintContract insertOrGetContract(
		UUID companyId,
		UUID taskId,
		UUID runId,
		int contractVersion,
		String contractHash,
		List<SprintCriterion> criteria
	) {
		Optional<FrozenSprintContract> existing = findContractByRun(companyId, runId);
		if (existing.isPresent()) {
			return existing.get();
		}
		UUID id = UUID.randomUUID();
		String criteriaJson = json.writeValueAsString(criteria == null ? List.of() : criteria);
		db.execute("""
			insert into shiftwork_work.run_sprint_contracts (
			  id, company_id, task_id, run_id, contract_version, contract_hash, criteria_json
			) values (?, ?, ?, ?, ?, ?, cast(? as jsonb))
			on conflict (run_id) do nothing
			""", id, companyId, taskId, runId, contractVersion, contractHash, criteriaJson);
		return findContractByRun(companyId, runId)
			.orElseThrow(() -> new IllegalStateException("Failed to persist frozen sprint contract for run " + runId));
	}

	@Override
	public Optional<FrozenSprintContract> findContractByRun(UUID companyId, UUID runId) {
		return db.fetchOptional("""
			select id, company_id, task_id, run_id, contract_version, contract_hash, criteria_json, frozen_at
			  from shiftwork_work.run_sprint_contracts
			 where company_id = ? and run_id = ?
			""", companyId, runId).map(this::mapContract);
	}

	@Override
	public RunVerificationRecord insertVerification(
		UUID verificationId,
		UUID companyId,
		UUID runId,
		UUID taskId,
		String toolName,
		VerificationLifecycleStatus status,
		String entryPath,
		List<String> routes,
		List<ViewportCheckResult> checks,
		int consoleErrorCount,
		int pageErrorCount,
		int failedAssetCount,
		int brokenImageCount,
		int overflowCount,
		String summary,
		Instant completedAt
	) {
		UUID id = verificationId == null ? UUID.randomUUID() : verificationId;
		String routesJson = json.writeValueAsString(routes == null ? List.of() : routes);
		String checksJson = json.writeValueAsString(checks == null ? List.of() : checks);
		Record row = db.fetchSingle("""
			insert into shiftwork_work.run_verifications (
			  id, company_id, run_id, task_id, tool_name, status, entry_path,
			  routes_json, checks_json, console_error_count, page_error_count,
			  failed_asset_count, broken_image_count, overflow_count, summary, completed_at
			) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), ?, ?, ?, ?, ?, ?, cast(? as timestamptz))
			returning id, company_id, run_id, task_id, tool_name, status, entry_path,
			          routes_json, checks_json, console_error_count, page_error_count,
			          failed_asset_count, broken_image_count, overflow_count, summary, created_at, completed_at
			""", id, companyId, runId, taskId, toolName, status.name(), entryPath,
			routesJson, checksJson, consoleErrorCount, pageErrorCount,
			failedAssetCount, brokenImageCount, overflowCount, summary == null ? "" : summary, completedAt);
		return mapVerification(row, List.of());
	}

	@Override
	public ArtifactRecord insertArtifact(
		UUID artifactId,
		UUID companyId,
		UUID runId,
		UUID verificationId,
		String route,
		String viewport,
		String contentType,
		String storageKey,
		long byteSize,
		String sha256
	) {
		UUID id = artifactId == null ? UUID.randomUUID() : artifactId;
		return db.fetchSingle("""
			insert into shiftwork_work.run_verification_artifacts (
			  id, company_id, run_id, verification_id, route, viewport,
			  content_type, storage_key, byte_size, sha256
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			returning id, company_id, run_id, verification_id, route, viewport,
			          content_type, storage_key, byte_size, sha256, created_at
			""", id, companyId, runId, verificationId, route, viewport, contentType, storageKey, byteSize, sha256)
			.map(PostgresVerificationRepository::mapArtifact);
	}

	@Override
	public Optional<RunVerificationRecord> findLatestVerification(UUID companyId, UUID runId) {
		Optional<Record> row = db.fetchOptional("""
			select id, company_id, run_id, task_id, tool_name, status, entry_path,
			       routes_json, checks_json, console_error_count, page_error_count,
			       failed_asset_count, broken_image_count, overflow_count, summary, created_at, completed_at
			  from shiftwork_work.run_verifications
			 where company_id = ? and run_id = ?
			 order by created_at desc, id desc
			 limit 1
			""", companyId, runId);
		if (row.isEmpty()) {
			return Optional.empty();
		}
		UUID verificationId = row.get().get("id", UUID.class);
		List<ArtifactRecord> artifacts = listArtifactsByVerification(companyId, runId, verificationId);
		return Optional.of(mapVerification(row.get(), artifacts));
	}

	@Override
	public List<ArtifactRecord> listArtifactsByVerification(UUID companyId, UUID runId, UUID verificationId) {
		return db.fetch("""
			select id, company_id, run_id, verification_id, route, viewport,
			       content_type, storage_key, byte_size, sha256, created_at
			  from shiftwork_work.run_verification_artifacts
			 where company_id = ? and run_id = ? and verification_id = ?
			 order by created_at asc, id asc
			""", companyId, runId, verificationId).map(PostgresVerificationRepository::mapArtifact);
	}

	@Override
	public Optional<ArtifactRecord> findArtifactById(UUID companyId, UUID runId, UUID artifactId) {
		return db.fetchOptional("""
			select id, company_id, run_id, verification_id, route, viewport,
			       content_type, storage_key, byte_size, sha256, created_at
			  from shiftwork_work.run_verification_artifacts
			 where company_id = ? and run_id = ? and id = ?
			""", companyId, runId, artifactId).map(PostgresVerificationRepository::mapArtifact);
	}

	@Override
	public RunEvaluationRound upsertEvaluationRound(
		UUID evaluationId,
		UUID companyId,
		UUID runId,
		UUID taskId,
		UUID contractId,
		int roundNumber,
		VerificationLifecycleStatus status,
		String evaluatorSessionId,
		String evaluatorEngineId,
		List<CriterionEvaluationResult> criteriaResults,
		List<EvaluationFinding> findings,
		String summary,
		Instant completedAt
	) {
		UUID id = evaluationId == null ? UUID.randomUUID() : evaluationId;
		String criteriaJson = json.writeValueAsString(criteriaResults == null ? List.of() : criteriaResults);
		String findingsJson = json.writeValueAsString(findings == null ? List.of() : findings);
		Record row = db.fetchSingle("""
			insert into shiftwork_work.run_evaluations (
			  id, company_id, run_id, task_id, contract_id, round_number, status,
			  evaluator_session_id, evaluator_engine_id, criteria_results_json, findings_json, summary, completed_at
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), ?, cast(? as timestamptz))
			on conflict (run_id, round_number) do update set
			  status = excluded.status,
			  evaluator_session_id = coalesce(excluded.evaluator_session_id, shiftwork_work.run_evaluations.evaluator_session_id),
			  evaluator_engine_id = coalesce(excluded.evaluator_engine_id, shiftwork_work.run_evaluations.evaluator_engine_id),
			  criteria_results_json = excluded.criteria_results_json,
			  findings_json = excluded.findings_json,
			  summary = excluded.summary,
			  completed_at = excluded.completed_at
			returning id, company_id, run_id, task_id, contract_id, round_number, status,
			          evaluator_session_id, evaluator_engine_id, criteria_results_json, findings_json,
			          summary, created_at, completed_at
			""", id, companyId, runId, taskId, contractId, roundNumber, status.name(),
			evaluatorSessionId, evaluatorEngineId, criteriaJson, findingsJson,
			summary == null ? "" : summary, completedAt);
		return mapEvaluation(row);
	}

	@Override
	public List<RunEvaluationRound> listEvaluationsByRun(UUID companyId, UUID runId) {
		return db.fetch("""
			select id, company_id, run_id, task_id, contract_id, round_number, status,
			       evaluator_session_id, evaluator_engine_id, criteria_results_json, findings_json,
			       summary, created_at, completed_at
			  from shiftwork_work.run_evaluations
			 where company_id = ? and run_id = ?
			 order by round_number asc
			""", companyId, runId).map(this::mapEvaluation);
	}

	@Override
	public void updateRunVerificationStatus(UUID companyId, UUID runId, VerificationLifecycleStatus status) {
		db.execute("""
			update shiftwork_work.task_runs
			   set verification_status = ?
			 where company_id = ? and id = ?
			""", status.name(), companyId, runId);
	}

	@Override
	public void updateRunEvaluationStatus(UUID companyId, UUID runId, VerificationLifecycleStatus status, int roundsCount) {
		db.execute("""
			update shiftwork_work.task_runs
			   set evaluation_status = ?, evaluation_rounds = ?
			 where company_id = ? and id = ?
			""", status.name(), Math.max(0, roundsCount), companyId, runId);
	}

	private FrozenSprintContract mapContract(Record r) {
		String rawCriteria = jsonString(r.get("criteria_json"));
		List<SprintCriterion> criteria = rawCriteria == null ? List.of() : json.readValue(rawCriteria, CRITERIA_LIST);
		return new FrozenSprintContract(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("contract_version", int.class),
			r.get("contract_hash", String.class),
			criteria,
			r.get("frozen_at", Instant.class)
		);
	}

	private RunVerificationRecord mapVerification(Record r, List<ArtifactRecord> artifacts) {
		UUID companyId = r.get("company_id", UUID.class);
		UUID runId = r.get("run_id", UUID.class);
		String rawRoutes = jsonString(r.get("routes_json"));
		String rawChecks = jsonString(r.get("checks_json"));
		List<String> routes = rawRoutes == null ? List.of() : json.readValue(rawRoutes, STRING_LIST);
		List<ViewportCheckResult> checks = rawChecks == null ? List.of() : json.readValue(rawChecks, VIEWPORT_CHECKS_LIST);
		var summaries = artifacts.stream()
			.map(a -> a.toSummary("/api/companies/" + companyId + "/runs/" + runId + "/verification/artifacts/" + a.id()))
			.toList();
		return new RunVerificationRecord(
			r.get("id", UUID.class),
			companyId,
			runId,
			r.get("task_id", UUID.class),
			r.get("tool_name", String.class),
			VerificationLifecycleStatus.valueOf(r.get("status", String.class)),
			r.get("entry_path", String.class),
			routes,
			checks,
			r.get("console_error_count", int.class),
			r.get("page_error_count", int.class),
			r.get("failed_asset_count", int.class),
			r.get("broken_image_count", int.class),
			r.get("overflow_count", int.class),
			r.get("summary", String.class),
			summaries,
			r.get("created_at", Instant.class),
			r.get("completed_at", Instant.class)
		);
	}

	private static ArtifactRecord mapArtifact(Record r) {
		return new ArtifactRecord(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("verification_id", UUID.class),
			r.get("route", String.class),
			r.get("viewport", String.class),
			r.get("content_type", String.class),
			r.get("storage_key", String.class),
			r.get("byte_size", long.class),
			r.get("sha256", String.class),
			r.get("created_at", Instant.class)
		);
	}

	private RunEvaluationRound mapEvaluation(Record r) {
		String rawCriteria = jsonString(r.get("criteria_results_json"));
		String rawFindings = jsonString(r.get("findings_json"));
		List<CriterionEvaluationResult> criteria = rawCriteria == null ? List.of() : json.readValue(rawCriteria, CRITERION_RESULTS_LIST);
		List<EvaluationFinding> findings = rawFindings == null ? List.of() : json.readValue(rawFindings, FINDINGS_LIST);
		return new RunEvaluationRound(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("contract_id", UUID.class),
			r.get("round_number", int.class),
			VerificationLifecycleStatus.valueOf(r.get("status", String.class)),
			r.get("evaluator_session_id", String.class),
			r.get("evaluator_engine_id", String.class),
			criteria,
			findings,
			r.get("summary", String.class),
			r.get("created_at", Instant.class),
			r.get("completed_at", Instant.class)
		);
	}

	private static String jsonString(Object value) {
		if (value == null) return null;
		if (value instanceof JSONB jsonb) return jsonb.data();
		return value.toString();
	}
}
