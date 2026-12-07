package com.shiftwork.task;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskWorkProductRepository;
import com.shiftwork.database.repository.TaskWorkProductRepository.UpsertWorkProduct;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskModels.TaskActivityChange;
import com.shiftwork.domain.TaskPhase4Models.ExternalObjectRef;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewDecision;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProduct;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProductSummaryCounts;
import com.shiftwork.run.RunService;
import com.shiftwork.workspace.ExecutionWorkspaceManager.MergeBranchResult;
import com.shiftwork.workspace.ExecutionWorkspaceManager.RunCommitInfo;
import com.shiftwork.workspace.ExecutionWorkspaceManager.RunDiffInspection;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages task-level deliverables ({@code task_work_products}), external sync objects ({@code external_objects}),
 * run completion commit/branch ingestion, Git diffs, and Approve &amp; Merge operations.
 */
@Service
public class TaskWorkProductService {

	public record ReportedCommit(
		String sha,
		String shortSha,
		String subject,
		String authorName,
		String committedAt
	) {}

	public record WorkProductDiffView(
		UUID workProductId,
		String branchName,
		String baseCommitSha,
		String commitSha,
		TaskDiffStat diffStat,
		String patchText,
		boolean truncated
	) {}

	public record WorkProductMergeView(
		TaskWorkProduct workProduct,
		String targetBranch,
		String mergeCommitSha,
		boolean fastForward
	) {}

	public record ApproveAndMergeResult(
		WorkProductMergeView merge,
		TaskReviewDecision reviewDecision,
		TaskStatus taskStatus
	) {}

	private final TaskWorkProductRepository workProducts;
	private final CompanyService companies;
	private final ObjectProvider<TaskService> taskServiceProvider;
	private final CompanyWorkspaceService workspaceService;
	private final ObjectProvider<RunService> runServiceProvider;
	private final ObjectProvider<TaskReviewService> reviewServiceProvider;
	private final AuditService audit;
	@Autowired(required = false)
	@org.springframework.context.annotation.Lazy
	private com.shiftwork.company.GitHubAppService githubAppService;

	TaskWorkProductService(
		TaskWorkProductRepository workProducts,
		CompanyService companies,
		ObjectProvider<TaskService> taskServiceProvider,
		CompanyWorkspaceService workspaceService,
		ObjectProvider<RunService> runServiceProvider,
		AuditService audit
	) {
		this(workProducts, companies, taskServiceProvider, workspaceService, runServiceProvider, null, audit);
	}

	@Autowired
	TaskWorkProductService(
		TaskWorkProductRepository workProducts,
		CompanyService companies,
		ObjectProvider<TaskService> taskServiceProvider,
		CompanyWorkspaceService workspaceService,
		ObjectProvider<RunService> runServiceProvider,
		ObjectProvider<TaskReviewService> reviewServiceProvider,
		AuditService audit
	) {
		this.workProducts = workProducts;
		this.companies = companies;
		this.taskServiceProvider = taskServiceProvider;
		this.workspaceService = workspaceService;
		this.runServiceProvider = runServiceProvider;
		this.reviewServiceProvider = reviewServiceProvider;
		this.audit = audit;
	}

	public List<TaskWorkProduct> list(AuthenticatedUser user, UUID companyId, UUID taskId) {
		TaskService tasks = taskServiceProvider.getObject();
		tasks.get(user, companyId, taskId, false);
		return workProducts.listByTask(companyId, taskId);
	}

	public List<TaskWorkProduct> listRuntime(UUID companyId, UUID taskId) {
		return workProducts.listByTask(companyId, taskId);
	}

	public TaskWorkProductSummaryCounts summarizeRuntime(UUID companyId, UUID taskId) {
		return workProducts.summarizeByTask(companyId, taskId);
	}

	@Transactional
	public TaskWorkProduct create(
		AuthenticatedUser user,
		UUID companyId,
		UUID taskId,
		TaskWorkProductType productType,
		TaskWorkProductProvider provider,
		String externalId,
		String title,
		String url,
		String branchName,
		String commitSha,
		String baseCommitSha,
		UUID runId,
		TaskDiffStat diffStat,
		TaskWorkProductStatus status,
		Boolean isPrimary,
		Map<String, Object> metadata,
		String externalObjectType,
		String externalState,
		String externalReviewState
	) {
		UUID actor = companies.requireOwner(user, companyId);
		TaskService tasks = taskServiceProvider.getObject();
		Detail task = tasks.runtimeTask(companyId, taskId, actor);
		return createInternal(
			companyId, task, runId, productType, provider, externalId, title, url,
			branchName, commitSha, baseCommitSha, diffStat, status,
			Boolean.TRUE.equals(isPrimary), metadata,
			externalObjectType, externalState, externalReviewState,
			TaskActorType.USER, actor, null);
	}

	@Transactional
	public TaskWorkProduct createFromAgent(
		UUID companyId,
		UUID agentId,
		UUID runId,
		UUID taskId,
		TaskWorkProductType productType,
		TaskWorkProductProvider provider,
		String externalId,
		String title,
		String url,
		String branchName,
		String commitSha,
		String baseCommitSha,
		TaskDiffStat diffStat,
		TaskWorkProductStatus status,
		Boolean isPrimary,
		Map<String, Object> metadata
	) {
		TaskService tasks = taskServiceProvider.getObject();
		Detail task = tasks.runtimeTask(companyId, taskId, null);
		return createInternal(
			companyId, task, runId, productType, provider, externalId, title, url,
			branchName, commitSha, baseCommitSha, diffStat, status,
			Boolean.TRUE.equals(isPrimary), metadata,
			null, null, null,
			TaskActorType.AGENT, null, agentId);
	}

	private TaskWorkProduct createInternal(
		UUID companyId,
		Detail task,
		UUID runId,
		TaskWorkProductType productType,
		TaskWorkProductProvider provider,
		String externalId,
		String title,
		String url,
		String branchName,
		String commitSha,
		String baseCommitSha,
		TaskDiffStat diffStat,
		TaskWorkProductStatus status,
		boolean isPrimary,
		Map<String, Object> metadata,
		String externalObjectType,
		String externalState,
		String externalReviewState,
		TaskActorType actorType,
		UUID actorUserId,
		UUID actorAgentId
	) {
		if (productType == null) {
			throw ApiException.invalid("INVALID_WORK_PRODUCT", "productType is required");
		}
		String cleanTitle = TextUtils.stripToNull(title);
		if (cleanTitle == null) {
			throw ApiException.invalid("INVALID_WORK_PRODUCT", "title is required");
		}
		TaskWorkProductProvider effectiveProvider = provider != null ? provider : defaultProviderFor(productType);
		String cleanUrl = validateAndNormalizeUrl(url);
		String cleanExternalId = TextUtils.stripToNull(externalId);
		if (cleanExternalId == null) {
			if (productType == TaskWorkProductType.PULL_REQUEST && cleanUrl != null) cleanExternalId = "pr:" + cleanUrl;
			else if (productType == TaskWorkProductType.COMMIT && !TextUtils.isBlank(commitSha)) cleanExternalId = "commit:" + commitSha.strip();
			else if (productType == TaskWorkProductType.BRANCH && !TextUtils.isBlank(branchName)) cleanExternalId = "branch:" + branchName.strip();
		}

		UUID externalObjectId = null;
		if (cleanExternalId != null && (effectiveProvider == TaskWorkProductProvider.GITHUB || externalObjectType != null)) {
			String objType = TextUtils.defaultIfBlank(externalObjectType,
				switch (productType) {
					case PULL_REQUEST -> "PULL_REQUEST";
					case COMMIT -> "COMMIT";
					case BRANCH -> "BRANCH";
					case PREVIEW_URL -> "PREVIEW";
					default -> "OTHER";
				});
			ExternalObjectRef ext = workProducts.upsertExternalObject(
				companyId,
				effectiveProvider == TaskWorkProductProvider.GITHUB ? "GITHUB" : "SHIFTWORK",
				objType,
				cleanExternalId,
				cleanUrl,
				cleanTitle,
				TextUtils.stripToNull(externalState),
				TextUtils.stripToNull(externalReviewState),
				metadata);
			externalObjectId = ext.id();
		}

		TaskWorkProduct saved = workProducts.upsert(new UpsertWorkProduct(
			companyId,
			task.summary().id(),
			runId,
			externalObjectId,
			productType,
			effectiveProvider,
			cleanExternalId,
			TextUtils.truncate(cleanTitle, 300),
			cleanUrl,
			TextUtils.stripToNull(branchName),
			TextUtils.stripToNull(commitSha),
			TextUtils.stripToNull(baseCommitSha),
			diffStat,
			status == null ? TaskWorkProductStatus.ACTIVE : status,
			isPrimary,
			metadata,
			actorType,
			actorUserId,
			actorAgentId
		));

		TaskService tasks = taskServiceProvider.getObject();
		TaskActivityActorType activityActor = actorType == TaskActorType.AGENT
			? TaskActivityActorType.AGENT
			: actorType == TaskActorType.USER ? TaskActivityActorType.USER : TaskActivityActorType.SYSTEM;
		tasks.recordCustomActivity(companyId, task.summary().id(), activityActor, actorUserId, actorAgentId, runId,
			AuditAction.TASK_WORK_PRODUCT_LINKED, TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("workProducts", null, saved.id().toString(), null,
				saved.productType().name() + ": " + saved.title())),
			"Linked " + saved.productType().name().toLowerCase(Locale.ROOT) + " work product: " + saved.title(),
			Map.of("workProductId", saved.id().toString(), "productType", saved.productType().name(),
				"provider", saved.provider().name()));
		audit.record(companyId, actorAgentId, runId, actorUserId, AuditAction.TASK_WORK_PRODUCT_LINKED,
			"TASK", task.summary().id(), "Linked work product " + saved.title());
		return saved;
	}

	@Transactional
	public TaskWorkProduct update(
		AuthenticatedUser user,
		UUID companyId,
		UUID taskId,
		UUID workProductId,
		String title,
		String url,
		TaskWorkProductStatus status,
		Boolean isPrimary,
		TaskDiffStat diffStat,
		Map<String, Object> metadata
	) {
		UUID actor = companies.requireOwner(user, companyId);
		TaskService tasks = taskServiceProvider.getObject();
		tasks.runtimeTask(companyId, taskId, actor);
		TaskWorkProduct existing = workProducts.findById(companyId, taskId, workProductId)
			.orElseThrow(ApiException::notFound);
		String validatedUrl = url == null ? null : (url.isBlank() ? "" : validateAndNormalizeUrl(url));
		TaskWorkProduct updated = workProducts.update(
			companyId, taskId, workProductId, title, validatedUrl, status, isPrimary, diffStat, metadata)
			.orElseThrow(ApiException::notFound);

		if (existing.status() != updated.status() || !Objects.equals(existing.title(), updated.title())
			|| existing.isPrimary() != updated.isPrimary()) {
			tasks.recordCustomActivity(companyId, taskId, TaskActivityActorType.USER, actor, null, updated.runId(),
				AuditAction.TASK_WORK_PRODUCT_UPDATED, TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("workProducts", existing.status().name(), updated.status().name(),
					existing.title(), updated.title() + " (" + updated.status().name() + ")")),
				"Updated work product " + updated.title(),
				Map.of("workProductId", updated.id().toString(), "status", updated.status().name()));
		}
		audit.record(companyId, null, updated.runId(), actor, AuditAction.TASK_WORK_PRODUCT_UPDATED,
			"TASK", taskId, "Updated work product " + updated.title());
		return updated;
	}

	@Transactional
	public void delete(AuthenticatedUser user, UUID companyId, UUID taskId, UUID workProductId) {
		UUID actor = companies.requireOwner(user, companyId);
		TaskService tasks = taskServiceProvider.getObject();
		tasks.runtimeTask(companyId, taskId, actor);
		if (!workProducts.delete(companyId, taskId, workProductId)) {
			throw ApiException.notFound();
		}
	}

	public WorkProductDiffView inspectDiff(AuthenticatedUser user, UUID companyId, UUID taskId,
		UUID workProductId, boolean includePatch) {
		TaskService tasks = taskServiceProvider.getObject();
		tasks.get(user, companyId, taskId, false);
		TaskWorkProduct wp = workProducts.findById(companyId, taskId, workProductId)
			.orElseThrow(ApiException::notFound);
		String headRef = !TextUtils.isBlank(wp.commitSha()) ? wp.commitSha() : wp.branchName();
		if (TextUtils.isBlank(headRef)) {
			return new WorkProductDiffView(wp.id(), wp.branchName(), wp.baseCommitSha(), wp.commitSha(),
				wp.diffStat(), "", false);
		}
		RunDiffInspection inspection = workspaceService.inspectBranchDiff(companyId, wp.baseCommitSha(), headRef, includePatch);
		TaskDiffStat effectiveStat = inspection.diffStat().filesChanged() > 0 ? inspection.diffStat() : wp.diffStat();
		return new WorkProductDiffView(wp.id(), wp.branchName(), inspection.baseCommitSha(), inspection.headCommitSha(),
			effectiveStat, inspection.patchText(), inspection.patchTruncated());
	}

	@Transactional
	public WorkProductMergeView mergeBranchWorkProduct(AuthenticatedUser user, UUID companyId, UUID taskId,
		UUID workProductId, String commitMessage) {
		UUID actor = companies.requireOwner(user, companyId);
		TaskService tasks = taskServiceProvider.getObject();
		Detail task = tasks.runtimeTask(companyId, taskId, actor);
		TaskWorkProduct wp = workProducts.findById(companyId, taskId, workProductId)
			.orElseThrow(ApiException::notFound);
		String sourceBranch = wp.branchName();
		if (TextUtils.isBlank(sourceBranch)) {
			throw ApiException.invalid("WORK_PRODUCT_NOT_MERGEABLE", "Only branch work products can be merged");
		}
		String defaultBranch = "main";
		try {
			var wsInfo = workspaceService.ensureInitializedAndInspect(companyId, null);
			if (wsInfo != null && !TextUtils.isBlank(wsInfo.defaultBranch())) {
				defaultBranch = wsInfo.defaultBranch().strip();
			}
		} catch (RuntimeException ignored) {}
		if (sourceBranch.strip().equals(defaultBranch)) {
			throw ApiException.invalid("WORK_PRODUCT_NOT_MERGEABLE",
				"Cannot merge default branch (" + defaultBranch + ") into itself");
		}
		MergeBranchResult result;
		try {
			result = workspaceService.mergeRunBranch(
				companyId, wp.runId(), sourceBranch, null, commitMessage, task.summary().issueKey());
		} catch (IllegalArgumentException ex) {
			throw ApiException.invalid("WORK_PRODUCT_NOT_MERGEABLE", ex.getMessage());
		} catch (RuntimeException ex) {
			throw ApiException.conflict("MERGE_FAILED", ex.getMessage());
		}
		if (result.conflicted() || !result.merged()) {
			throw new ApiException(HttpStatus.CONFLICT, "MERGE_CONFLICT",
				"Merging branch " + sourceBranch + " into " + result.targetBranch() + " resulted in conflicts: "
					+ TextUtils.defaultIfBlank(result.conflictSummary(), "resolve conflicts before merging"),
				Map.of("branchName", sourceBranch, "targetBranch", result.targetBranch()));
		}
		Map<String, Object> mergedMeta = new LinkedHashMap<>(wp.metadata());
		mergedMeta.put("mergedIntoBranch", result.targetBranch());
		if (result.mergeCommitSha() != null) mergedMeta.put("mergeCommitSha", result.mergeCommitSha());
		mergedMeta.put("fastForward", result.fastForward());
		TaskWorkProduct updated = workProducts.update(
			companyId, taskId, workProductId, null, null, TaskWorkProductStatus.MERGED, null, null, mergedMeta)
			.orElse(wp);
		if (wp.runId() != null) {
			RunService runs = runServiceProvider.getIfAvailable();
			if (runs != null) {
				runs.markRunWorkspaceMerged(companyId, wp.runId(), result.mergeCommitSha());
			}
		}
		tasks.recordCustomActivity(companyId, taskId, TaskActivityActorType.USER, actor, null, wp.runId(),
			AuditAction.TASK_WORK_PRODUCT_MERGED, TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("workProducts", wp.status().name(), "MERGED",
				sourceBranch, "Merged into " + result.targetBranch())),
			"Merged branch " + sourceBranch + " into " + result.targetBranch(),
			mergedMeta);
		audit.record(companyId, null, wp.runId(), actor, AuditAction.TASK_WORK_PRODUCT_MERGED,
			"TASK", taskId, "Merged branch " + sourceBranch);
		return new WorkProductMergeView(updated, result.targetBranch(), result.mergeCommitSha(), result.fastForward());
	}

	@Transactional
	public ApproveAndMergeResult approveAndMerge(
		AuthenticatedUser user,
		UUID companyId,
		UUID taskId,
		UUID workProductId,
		String commitMessage,
		String note,
		String expectedHeadCommitSha,
		Integer expectedContractVersion,
		Boolean markTaskDone
	) {
		UUID actor = companies.requireOwner(user, companyId);
		TaskService tasks = taskServiceProvider.getObject();
		Detail task = tasks.runtimeTask(companyId, taskId, actor);
		if (expectedContractVersion != null && task.summary().contractVersion() != expectedContractVersion) {
			throw ApiException.conflict("STALE_CONTRACT",
				"Task contract version changed (expected " + expectedContractVersion + ", actual "
					+ task.summary().contractVersion() + "); refresh before approving and merging.");
		}
		TaskWorkProduct wp;
		if (workProductId != null) {
			wp = workProducts.findById(companyId, taskId, workProductId).orElseThrow(ApiException::notFound);
		} else {
			var all = workProducts.listByTask(companyId, taskId);
			wp = all.stream()
				.filter(p -> p.productType() == TaskWorkProductType.PULL_REQUEST
					&& p.provider() == TaskWorkProductProvider.GITHUB
					&& (p.status() == TaskWorkProductStatus.ACTIVE || p.status() == TaskWorkProductStatus.READY_FOR_REVIEW))
				.findFirst()
				.or(() -> all.stream()
					.filter(p -> p.productType() == TaskWorkProductType.BRANCH && !TextUtils.isBlank(p.branchName()))
					.findFirst())
				.orElseThrow(() -> ApiException.invalid("WORK_PRODUCT_NOT_MERGEABLE",
					"No mergeable branch or pull request work product found on task"));
		}
		if (wp.status() == TaskWorkProductStatus.MERGED) {
			throw ApiException.conflict("ALREADY_MERGED", "Work product is already merged");
		}
		if (wp.status() == TaskWorkProductStatus.CLOSED) {
			throw ApiException.invalid("WORK_PRODUCT_NOT_MERGEABLE", "Closed work products cannot be merged");
		}
		if (!TextUtils.isBlank(expectedHeadCommitSha)
			&& !expectedHeadCommitSha.strip().equals(TextUtils.stripToNull(wp.commitSha()))) {
			throw ApiException.conflict("STALE_HEAD",
				"Branch head commit changed (expected " + expectedHeadCommitSha.strip() + ", actual "
					+ TextUtils.defaultIfBlank(wp.commitSha(), "none") + "); inspect updated diff first.");
		}

		WorkProductMergeView mergeView;
		if (wp.productType() == TaskWorkProductType.PULL_REQUEST && wp.provider() == TaskWorkProductProvider.GITHUB) {
			if (githubAppService == null || TextUtils.isBlank(wp.externalId())) {
				throw ApiException.invalid("GITHUB_PR_MERGE_UNAVAILABLE", "GitHub App merge is not configured for this PR");
			}
			long prNumber = Long.parseLong(wp.externalId().strip());
			var prMerge = githubAppService.mergePullRequest(companyId, prNumber,
				TextUtils.defaultIfBlank(commitMessage, wp.title()), wp.commitSha());
			if (!prMerge.merged()) {
				throw ApiException.conflict("GITHUB_MERGE_FAILED", prMerge.message());
			}
			TaskWorkProduct updated = workProducts.update(
				companyId, taskId, wp.id(), null, null, TaskWorkProductStatus.MERGED, null, null, wp.metadata())
				.orElse(wp);
			mergeView = new WorkProductMergeView(updated, "github", prMerge.sha(), false);
		} else {
			mergeView = mergeBranchWorkProduct(user, companyId, taskId, wp.id(), commitMessage);
		}
		TaskReviewDecision decision = null;
		TaskReviewService reviewService = reviewServiceProvider == null ? null : reviewServiceProvider.getIfAvailable();
		if (reviewService != null) {
			decision = reviewService.submitHumanDecision(
				user,
				companyId,
				taskId,
				TaskReviewOutcome.APPROVED,
				TextUtils.defaultIfBlank(note, "Approved and merged " + wp.branchName()),
				wp.runId(),
				wp.id(),
				null
			);
		}
		TaskStatus finalTaskStatus = task.summary().status();
		if (markTaskDone == null || Boolean.TRUE.equals(markTaskDone)) {
			finalTaskStatus = tasks.tryTransitionToDoneAfterMerge(user, companyId, taskId);
		}
		return new ApproveAndMergeResult(mergeView, decision, finalTaskStatus);
	}

	@Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
	public void recordRunCompletionProducts(
		UUID companyId,
		UUID taskId,
		UUID runId,
		UUID agentId,
		String baseCommitSha,
		String runBranch,
		String headCommitSha,
		List<ReportedCommit> reportedCommits,
		TaskDiffStat reportedDiffStat,
		boolean hasChangesFlag,
		RunStatus terminalStatus
	) {
		if (companyId == null || taskId == null || runId == null) return;
		if (terminalStatus == RunStatus.CANCELLED) return;

		String effectiveBranch = TextUtils.defaultIfBlank(runBranch, "shiftwork/run/" + runId);
		String effectiveHead = TextUtils.stripToNull(headCommitSha);
		RunDiffInspection localDiff = workspaceService.inspectBranchDiff(
			companyId, baseCommitSha, TextUtils.defaultIfBlank(effectiveHead, effectiveBranch), false);

		List<RunCommitInfo> commits = localDiff.commits();
		TaskDiffStat diffStat = localDiff.diffStat();
		if ((commits == null || commits.isEmpty()) && reportedCommits != null && !reportedCommits.isEmpty()) {
			commits = reportedCommits.stream()
				.filter(c -> !TextUtils.isBlank(c.sha()) && !TextUtils.isBlank(c.subject()))
				.map(c -> new RunCommitInfo(
					c.sha().strip(),
					TextUtils.defaultIfBlank(c.shortSha(), c.sha().strip().substring(0, Math.min(7, c.sha().strip().length()))),
					c.subject().strip(),
					"",
					TextUtils.defaultIfBlank(c.authorName(), "Shiftwork Agent"),
					null,
					GitTaskTrailerParser.extractTaskKeys(c.subject(), effectiveBranch),
					runId,
					null))
				.toList();
		}
		if ((diffStat == null || diffStat.filesChanged() == 0) && reportedDiffStat != null) {
			diffStat = reportedDiffStat;
		}
		boolean branchAdvanced = !TextUtils.isBlank(localDiff.headCommitSha())
			&& !Objects.equals(localDiff.baseCommitSha(), localDiff.headCommitSha());
		boolean headAdvanced = !TextUtils.isBlank(effectiveHead) && !Objects.equals(baseCommitSha, effectiveHead);
		if (!branchAdvanced && !headAdvanced && (commits == null || commits.isEmpty()) && !hasChangesFlag) {
			return;
		}

		boolean hasExistingPrimary = workProducts.listByTask(companyId, taskId).stream()
			.anyMatch(TaskWorkProduct::isPrimary);
		TaskWorkProductStatus productStatus = terminalStatus == RunStatus.SUCCEEDED
			? TaskWorkProductStatus.READY_FOR_REVIEW
			: TaskWorkProductStatus.ACTIVE;

		TaskWorkProduct branchWp = workProducts.upsert(new UpsertWorkProduct(
			companyId,
			taskId,
			runId,
			null,
			TaskWorkProductType.BRANCH,
			TaskWorkProductProvider.SHIFTWORK_GIT,
			"branch:" + effectiveBranch,
			effectiveBranch,
			null,
			effectiveBranch,
			TextUtils.defaultIfBlank(localDiff.headCommitSha(), effectiveHead),
			TextUtils.defaultIfBlank(localDiff.baseCommitSha(), baseCommitSha),
			diffStat,
			productStatus,
			!hasExistingPrimary,
			Map.of("runId", runId.toString()),
			TaskActorType.AGENT,
			null,
			agentId
		));

		if (commits != null) {
			for (RunCommitInfo commit : commits) {
				Map<String, Object> commitMeta = new LinkedHashMap<>();
				commitMeta.put("shortSha", commit.shortSha());
				if (commit.authorName() != null) commitMeta.put("authorName", commit.authorName());
				if (commit.committedAt() != null) commitMeta.put("committedAt", commit.committedAt().toString());
				if (commit.taskKeys() != null && !commit.taskKeys().isEmpty()) {
					commitMeta.put("taskKeys", commit.taskKeys());
				}
				if (commit.runId() != null) commitMeta.put("trailerRunId", commit.runId().toString());
				workProducts.upsert(new UpsertWorkProduct(
					companyId,
					taskId,
					runId,
					null,
					TaskWorkProductType.COMMIT,
					TaskWorkProductProvider.SHIFTWORK_GIT,
					"commit:" + commit.sha(),
					commit.shortSha() + " · " + TextUtils.truncate(commit.subject(), 240),
					null,
					effectiveBranch,
					commit.sha(),
					null,
					commit.diffStat(),
					productStatus,
					false,
					commitMeta,
					TaskActorType.AGENT,
					null,
					agentId
				));
			}
		}

		TaskService tasks = taskServiceProvider.getIfAvailable();
		if (tasks != null) {
			int commitCount = commits == null ? 0 : commits.size();
			String summary = commitCount > 0
				? "Recorded branch " + effectiveBranch + " (" + commitCount + " commit" + (commitCount == 1 ? "" : "s") + ")"
				: "Recorded workspace branch " + effectiveBranch;
			tasks.recordCustomActivity(companyId, taskId, TaskActivityActorType.SYSTEM, null, agentId, runId,
				AuditAction.TASK_WORK_PRODUCT_LINKED, TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("workProducts", null, branchWp.id().toString(), null, effectiveBranch)),
				summary,
				Map.of("workProductId", branchWp.id().toString(), "branchName", effectiveBranch, "commitCount", commitCount));
		}
	}

	@Transactional
	public void updateStatusForRun(UUID companyId, UUID taskId, UUID runId, TaskWorkProductStatus status) {
		workProducts.updateStatusForRun(companyId, taskId, runId, status);
	}

	private static String validateAndNormalizeUrl(String url) {
		String cleanUrl = TextUtils.stripToNull(url);
		if (cleanUrl == null) return null;
		String lower = cleanUrl.toLowerCase(Locale.ROOT);
		boolean httpOrHttps = lower.startsWith("https://") || lower.startsWith("http://");
		boolean safeRelative = cleanUrl.startsWith("/")
			&& (cleanUrl.length() == 1 || (cleanUrl.charAt(1) != '/' && cleanUrl.charAt(1) != '\\'));
		if (!httpOrHttps && !safeRelative) {
			throw ApiException.invalid("INVALID_WORK_PRODUCT",
				"url must use http(s):// or a single-leading-slash relative preview path");
		}
		return cleanUrl;
	}

	private static TaskWorkProductProvider defaultProviderFor(TaskWorkProductType type) {
		return switch (type) {
			case BRANCH, COMMIT -> TaskWorkProductProvider.SHIFTWORK_GIT;
			case PULL_REQUEST -> TaskWorkProductProvider.GITHUB;
			case PREVIEW_URL, RUNTIME_SERVICE -> TaskWorkProductProvider.LOCAL_PREVIEW;
			case DOCUMENT -> TaskWorkProductProvider.SHIFTWORK_DOC;
			case ARTIFACT -> TaskWorkProductProvider.CUSTOM;
		};
	}
}
