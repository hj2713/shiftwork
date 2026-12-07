package com.shiftwork.company;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.database.repository.GitHubInstallationRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.Phase5HarnessModels.GitHubAppInstallation;
import com.shiftwork.domain.TaskPhase4Models.*;
import com.shiftwork.task.TaskWorkProductService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opt-in GitHub App integration (EXT-01): binds a Shiftwork company workspace to a
 * user-selected GitHub repository, enforces allowed-action policies, opens PRs for run branches,
 * and falls back cleanly to pure Shiftwork-managed local Git when disconnected.
 */
@Service
public class GitHubAppService {

	private static final Set<String> FORBIDDEN_ACTIONS = Set.of("FORCE_PUSH", "DELETE_DEFAULT_BRANCH");

	private final GitHubInstallationRepository repo;
	private final CompanyService companies;
	private final CompanyWorkspaceService workspaces;
	private final GitHubApiClient githubClient;
	private final AuditService audit;
	private final JsonMapper json;
	private final String webhookSecret;

	@Autowired(required = false)
	@org.springframework.context.annotation.Lazy
	private TaskWorkProductService workProducts;

	public GitHubAppService(
		GitHubInstallationRepository repo,
		CompanyService companies,
		CompanyWorkspaceService workspaces,
		GitHubApiClient githubClient,
		AuditService audit,
		JsonMapper json,
		@Value("${shiftwork.github.webhook-secret:}") String webhookSecret
	) {
		this.repo = repo;
		this.companies = companies;
		this.workspaces = workspaces;
		this.githubClient = githubClient;
		this.audit = audit;
		this.json = json;
		this.webhookSecret = webhookSecret == null ? "" : webhookSecret;
	}

	@Transactional
	public GitHubAppInstallation connectInstallation(
		AuthenticatedUser user,
		UUID companyId,
		long installationId,
		String accountLogin,
		String accountType,
		String repoFullName,
		String defaultBaseBranch,
		boolean openPrOnApprove,
		boolean autoPushRunBranches,
		List<String> allowedActions
	) {
		UUID actorId = companies.requireOwner(user, companyId);
		String cleanRepo = validateRepoFullName(repoFullName);
		String cleanBase = TextUtils.defaultIfBlank(defaultBaseBranch, "main");
		List<String> safeActions = (allowedActions == null || allowedActions.isEmpty())
			? List.of("READ_REPO", "CREATE_BRANCH", "OPEN_PR")
			: allowedActions.stream().filter(a -> !FORBIDDEN_ACTIONS.contains(a)).toList();

		GitHubAppInstallation saved = repo.upsertInstallation(
			companyId, installationId, accountLogin, accountType, cleanRepo,
			cleanBase, openPrOnApprove, autoPushRunBranches, safeActions, actorId
		);
		workspaces.updateExternalGitHubBinding(
			companyId, WorkspaceMode.EXTERNAL_GITHUB,
			"https://github.com/" + cleanRepo + ".git", cleanRepo
		);
		audit.record(companyId, null, null, actorId,
			"github.app.connected", "GITHUB_INSTALLATION", saved.id(),
			"Connected GitHub App installation " + installationId + " for " + cleanRepo);
		return saved;
	}

	public Optional<GitHubAppInstallation> getActiveInstallation(AuthenticatedUser user, UUID companyId) {
		companies.requireOwner(user, companyId);
		return repo.findActiveByCompany(companyId);
	}

	public Optional<GitHubAppInstallation> findActiveInstallationInternal(UUID companyId) {
		return repo.findActiveByCompany(companyId);
	}

	@Transactional
	public void disconnectInstallation(AuthenticatedUser user, UUID companyId) {
		UUID actorId = companies.requireOwner(user, companyId);
		repo.disconnectCompany(companyId);
		workspaces.updateExternalGitHubBinding(companyId, WorkspaceMode.SHIFTWORK_MANAGED, null, null);
		audit.record(companyId, null, null, actorId,
			"github.app.disconnected", "COMPANY", companyId, "Disconnected GitHub App");
	}

	@Transactional
	public GitHubAppInstallation updatePreferences(
		AuthenticatedUser user,
		UUID companyId,
		String repoFullName,
		String defaultBaseBranch,
		Boolean openPrOnApprove,
		Boolean autoPushRunBranches,
		List<String> allowedActions
	) {
		UUID actorId = companies.requireOwner(user, companyId);
		GitHubAppInstallation existing = repo.findActiveByCompany(companyId)
			.orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "GITHUB_NOT_CONNECTED",
				"GitHub App is not connected for this company"));
		String cleanRepo = TextUtils.isBlank(repoFullName) ? existing.repoFullName() : validateRepoFullName(repoFullName);
		String cleanBase = TextUtils.isBlank(defaultBaseBranch) ? existing.defaultBaseBranch() : defaultBaseBranch.strip();
		boolean nextOpenPr = openPrOnApprove == null ? existing.openPrOnApprove() : openPrOnApprove;
		boolean nextAutoPush = autoPushRunBranches == null ? existing.autoPushRunBranches() : autoPushRunBranches;
		List<String> nextActions = (allowedActions == null || allowedActions.isEmpty())
			? existing.allowedActions()
			: allowedActions.stream().filter(a -> !FORBIDDEN_ACTIONS.contains(a)).toList();

		GitHubAppInstallation updated = repo.upsertInstallation(
			companyId, existing.installationId(), existing.accountLogin(), existing.accountType(),
			cleanRepo, cleanBase, nextOpenPr, nextAutoPush, nextActions, actorId
		);
		workspaces.updateExternalGitHubBinding(
			companyId, WorkspaceMode.EXTERNAL_GITHUB,
			"https://github.com/" + cleanRepo + ".git", cleanRepo
		);
		return updated;
	}

	public void assertActionAllowed(GitHubAppInstallation installation, String action) {
		if (FORBIDDEN_ACTIONS.contains(action)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "GITHUB_ACTION_FORBIDDEN",
				"Action '" + action + "' is forbidden by Shiftwork EXT-01 safety policy");
		}
		if (installation.allowedActions() == null || !installation.allowedActions().contains(action)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "GITHUB_ACTION_NOT_GRANTED",
				"GitHub App installation does not allow action '" + action + "'");
		}
	}

	@Transactional
	public TaskWorkProduct openPullRequestForRun(
		AuthenticatedUser user,
		UUID companyId,
		UUID taskId,
		UUID runId,
		String headBranch,
		String title,
		String body
	) {
		companies.requireOwner(user, companyId);
		GitHubAppInstallation install = repo.findActiveByCompany(companyId)
			.orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "GITHUB_NOT_CONNECTED",
				"GitHub App is not connected for this company"));
		assertActionAllowed(install, "OPEN_PR");

		var pr = githubClient.createPullRequest(
			install.installationId(),
			install.repoFullName(),
			title,
			body,
			headBranch,
			install.defaultBaseBranch()
		);
		if (workProducts == null) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "WORK_PRODUCT_UNAVAILABLE",
				"Work product service is not available");
		}
		return workProducts.createFromAgent(
			companyId,
			null,
			runId,
			taskId,
			TaskWorkProductType.PULL_REQUEST,
			TaskWorkProductProvider.GITHUB,
			String.valueOf(pr.number()),
			title,
			pr.htmlUrl(),
			headBranch,
			pr.headSha(),
			null,
			null,
			TaskWorkProductStatus.ACTIVE,
			true,
			Map.of("prNumber", pr.number(), "repo", install.repoFullName(), "baseBranch", install.defaultBaseBranch())
		);
	}

	public GitHubApiClient.MergeResult mergePullRequest(
		UUID companyId,
		long prNumber,
		String commitTitle,
		String expectedHeadSha
	) {
		GitHubAppInstallation install = repo.findActiveByCompany(companyId)
			.orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "GITHUB_NOT_CONNECTED",
				"GitHub App is not connected for this company"));
		return githubClient.mergePullRequest(
			install.installationId(), install.repoFullName(), prNumber, commitTitle, expectedHeadSha
		);
	}

	public boolean verifyWebhookSignature(String signatureHeader, String payload) {
		if (TextUtils.isBlank(webhookSecret)) {
			return true;
		}
		if (signatureHeader == null || !signatureHeader.startsWith("sha256=")) {
			return false;
		}
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			byte[] digest = mac.doFinal((payload == null ? "" : payload).getBytes(StandardCharsets.UTF_8));
			String expected = "sha256=" + HexFormat.of().formatHex(digest);
			return MessageDigest.isEqual(
				expected.getBytes(StandardCharsets.UTF_8),
				signatureHeader.strip().getBytes(StandardCharsets.UTF_8)
			);
		} catch (Exception e) {
			return false;
		}
	}

	public Map<String, Object> handleWebhookEvent(String eventType, String rawPayload) {
		if (TextUtils.isBlank(rawPayload)) {
			return Map.of("handled", false, "reason", "empty_payload");
		}
		try {
			JsonNode root = json.readTree(rawPayload);
			long installationId = root.path("installation").path("id").asLong(0);
			String repoFullName = root.path("repository").path("full_name").asString("");
			Optional<GitHubAppInstallation> install = installationId > 0 && !repoFullName.isBlank()
				? repo.findByInstallationAndRepo(installationId, repoFullName)
				: Optional.empty();
			if (install.isEmpty()) {
				return Map.of("handled", false, "reason", "unmatched_installation");
			}
			String action = root.path("action").asString("");
			audit.record(install.get().companyId(), null, null, null,
				"github.webhook." + TextUtils.defaultIfBlank(eventType, "event"),
				"GITHUB_INSTALLATION", install.get().id(),
				"GitHub webhook " + eventType + " " + action + " on " + repoFullName);
			return Map.of("handled", true, "companyId", install.get().companyId().toString(), "event", eventType, "action", action);
		} catch (Exception e) {
			return Map.of("handled", false, "reason", "invalid_json");
		}
	}

	private static String validateRepoFullName(String raw) {
		String clean = raw == null ? "" : raw.strip();
		if (!clean.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_GITHUB_REPO",
				"Repository full name must match owner/repo");
		}
		return clean;
	}
}
