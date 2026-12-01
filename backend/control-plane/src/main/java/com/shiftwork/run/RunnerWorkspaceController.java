package com.shiftwork.run;

import com.shiftwork.domain.RunnerProtocol;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RunnerWorkspaceController {

	private final RunService runs;

	RunnerWorkspaceController(RunService runs) {
		this.runs = runs;
	}

	record UploadedBundleOutcome(String runBranch, String headCommitSha) {}

	@GetMapping("/api/runner/companies/{companyId}/workspace")
	RunnerProtocol.WorkspaceContext workspace(
		@AuthenticationPrincipal RunnerProtocol.Principal runner,
		@PathVariable UUID companyId
	) {
		return runs.runnerWorkspaceContext(runner, companyId);
	}

	@GetMapping(value = "/api/runner/companies/{companyId}/workspace/bundle", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
	ResponseEntity<byte[]> bundle(
		@AuthenticationPrincipal RunnerProtocol.Principal runner,
		@PathVariable UUID companyId
	) {
		byte[] bytes = runs.runnerWorkspaceBundle(runner, companyId);
		return ResponseEntity.ok()
			.header(HttpHeaders.CACHE_CONTROL, "no-store")
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.contentLength(bytes.length)
			.body(bytes);
	}

	@PostMapping(value = "/api/runner/runs/{runId}/workspace/bundle", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
	UploadedBundleOutcome uploadRunBundle(
		@AuthenticationPrincipal RunnerProtocol.Principal runner,
		@PathVariable UUID runId,
		@RequestBody byte[] bundleBytes
	) {
		return runs.importRunnerRunBundle(runner, runId, bundleBytes);
	}
}
