package com.shiftwork.company;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.Phase5HarnessModels.GitHubAppInstallation;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProduct;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}/integrations/github")
public class GitHubAppController {

	private final GitHubAppService github;

	public GitHubAppController(GitHubAppService github) {
		this.github = github;
	}

	@GetMapping
	public Map<String, Object> getStatus(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		var install = github.getActiveInstallation(user, companyId);
		return install.<Map<String, Object>>map(i -> Map.of("connected", true, "installation", i))
			.orElseGet(() -> Map.of("connected", false));
	}

	@PostMapping("/connect")
	@ResponseStatus(HttpStatus.CREATED)
	public GitHubAppInstallation connect(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody ConnectGitHubRequest input
	) {
		return github.connectInstallation(
			user,
			companyId,
			input.installationId(),
			input.accountLogin(),
			input.accountType(),
			input.repoFullName(),
			input.defaultBaseBranch(),
			input.openPrOnApprove() == null || input.openPrOnApprove(),
			input.autoPushRunBranches() == null || input.autoPushRunBranches(),
			input.allowedActions()
		);
	}

	@DeleteMapping
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void disconnect(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		github.disconnectInstallation(user, companyId);
	}

	@PatchMapping
	public GitHubAppInstallation updatePreferences(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestBody UpdateGitHubPreferencesRequest input
	) {
		return github.updatePreferences(
			user,
			companyId,
			input.repoFullName(),
			input.defaultBaseBranch(),
			input.openPrOnApprove(),
			input.autoPushRunBranches(),
			input.allowedActions()
		);
	}

	@PostMapping("/pull-requests")
	@ResponseStatus(HttpStatus.CREATED)
	public TaskWorkProduct openPullRequest(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody OpenPrRequest input
	) {
		return github.openPullRequestForRun(
			user,
			companyId,
			input.taskId(),
			input.runId(),
			input.headBranch(),
			input.title(),
			input.body()
		);
	}

	public record ConnectGitHubRequest(
		@NotNull Long installationId,
		String accountLogin,
		String accountType,
		@NotBlank String repoFullName,
		String defaultBaseBranch,
		Boolean openPrOnApprove,
		Boolean autoPushRunBranches,
		List<String> allowedActions
	) {}

	public record OpenPrRequest(
		@NotNull UUID taskId,
		UUID runId,
		@NotBlank String headBranch,
		@NotBlank String title,
		String body
	) {}

	public record UpdateGitHubPreferencesRequest(
		String repoFullName,
		String defaultBaseBranch,
		Boolean openPrOnApprove,
		Boolean autoPushRunBranches,
		List<String> allowedActions
	) {}
}
