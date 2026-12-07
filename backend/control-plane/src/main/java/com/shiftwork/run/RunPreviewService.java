package com.shiftwork.run;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.TaskRun;
import com.shiftwork.domain.VerificationModels.PreviewSessionInfo;
import com.shiftwork.security.CapabilityTokenService;
import com.shiftwork.security.CapabilityTokenService.PreviewTokenPayload;
import com.shiftwork.workspace.ExecutionWorkspaceManager.RunCommitInfo;
import com.shiftwork.workspace.ExecutionWorkspaceManager.RunDiffInspection;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

/**
 * Issues short-lived capability-scoped preview sessions and serves run workspace snapshots
 * under strict Content-Security-Policy and path-traversal isolation (D-133, RUN-07).
 */
@Service
public class RunPreviewService {

	public record PreviewAsset(
		byte[] bytes,
		MediaType mediaType
	) {}

	public record RunDiffView(
		UUID runId,
		UUID companyId,
		String branchName,
		String baseCommitSha,
		String headCommitSha,
		TaskDiffStat diffStat,
		List<RunCommitInfo> commits,
		String patchText,
		boolean patchTruncated
	) {}

	private static final Map<String, MediaType> MIME_BY_EXT = Map.ofEntries(
		Map.entry(".html", MediaType.parseMediaType("text/html; charset=utf-8")),
		Map.entry(".htm", MediaType.parseMediaType("text/html; charset=utf-8")),
		Map.entry(".css", MediaType.parseMediaType("text/css; charset=utf-8")),
		Map.entry(".js", MediaType.parseMediaType("application/javascript; charset=utf-8")),
		Map.entry(".mjs", MediaType.parseMediaType("application/javascript; charset=utf-8")),
		Map.entry(".json", MediaType.parseMediaType("application/json; charset=utf-8")),
		Map.entry(".svg", MediaType.parseMediaType("image/svg+xml")),
		Map.entry(".png", MediaType.IMAGE_PNG),
		Map.entry(".jpg", MediaType.IMAGE_JPEG),
		Map.entry(".jpeg", MediaType.IMAGE_JPEG),
		Map.entry(".gif", MediaType.IMAGE_GIF),
		Map.entry(".webp", MediaType.parseMediaType("image/webp")),
		Map.entry(".ico", MediaType.parseMediaType("image/x-icon")),
		Map.entry(".woff", MediaType.parseMediaType("font/woff")),
		Map.entry(".woff2", MediaType.parseMediaType("font/woff2")),
		Map.entry(".ttf", MediaType.parseMediaType("font/ttf")),
		Map.entry(".txt", MediaType.parseMediaType("text/plain; charset=utf-8"))
	);

	private final CompanyService companies;
	private final RunService runs;
	private final CompanyWorkspaceService workspaceService;
	private final CapabilityTokenService tokens;
	private final long tokenTtlSec;
	private final String previewBaseOrigin;

	public RunPreviewService(
		CompanyService companies,
		RunService runs,
		CompanyWorkspaceService workspaceService,
		CapabilityTokenService tokens,
		@Value("${shiftwork.preview.token-ttl-sec:900}") long tokenTtlSec,
		@Value("${shiftwork.preview.base-url:}") String previewBaseOrigin
	) {
		this.companies = companies;
		this.runs = runs;
		this.workspaceService = workspaceService;
		this.tokens = tokens;
		this.tokenTtlSec = Math.max(30L, Math.min(tokenTtlSec, 3600L));
		this.previewBaseOrigin = previewBaseOrigin == null ? "" : previewBaseOrigin.strip().replaceAll("/+$", "");
	}

	public PreviewSessionInfo createPreviewSession(
		AuthenticatedUser user,
		UUID companyId,
		UUID runId,
		String requestedEntryPath
	) {
		UUID actor = companies.requireOwner(user, companyId);
		TaskRun run = runs.findRuntimeRun(companyId, runId).orElseThrow(ApiException::notFound);
		String branchName = run.workspace() != null && !TextUtils.isBlank(run.workspace().runBranch())
			? run.workspace().runBranch()
			: "shiftwork/run/" + runId;
		String baseSha = run.workspace() != null ? run.workspace().baseCommitSha() : null;
		String commitSha = run.workspace() != null ? run.workspace().headCommitSha() : null;
		String refOrBranch = !TextUtils.isBlank(commitSha) ? commitSha : branchName;

		String entryPath = resolveEntryPath(companyId, runId, baseSha, refOrBranch, requestedEntryPath);
		String status = entryPath != null ? "READY" : "NO_ENTRY_FOUND";
		String effectiveEntry = TextUtils.defaultIfBlank(entryPath, "index.html");

		String token = tokens.mintPreviewToken(companyId, runId, actor, refOrBranch, effectiveEntry, tokenTtlSec);
		Instant expiresAt = Instant.now().plusSeconds(tokenTtlSec);
		String basePath = previewBaseOrigin + "/api/preview/runs/" + runId + "/t/" + token + "/";
		return new PreviewSessionInfo(
			companyId,
			runId,
			token,
			expiresAt,
			basePath + effectiveEntry,
			basePath,
			branchName,
			commitSha,
			effectiveEntry,
			status
		);
	}

	public PreviewAsset loadPreviewAsset(UUID runId, String token, String rawAssetPath) {
		PreviewTokenPayload payload = tokens.verifyPreviewToken(runId, token);
		String targetPath = TextUtils.isBlank(rawAssetPath) ? payload.entryPath() : rawAssetPath.strip().replaceFirst("^/+", "");
		if (targetPath.isEmpty()) {
			targetPath = TextUtils.defaultIfBlank(payload.entryPath(), "index.html");
		}
		byte[] bytes;
		try {
			bytes = workspaceService.readRunFile(payload.companyId(), payload.runId(), payload.refOrBranch(), targetPath);
			if (bytes == null && !targetPath.contains(".") && !targetPath.endsWith("/")) {
				bytes = workspaceService.readRunFile(payload.companyId(), payload.runId(), payload.refOrBranch(),
					targetPath + "/index.html");
				if (bytes != null) {
					targetPath = targetPath + "/index.html";
				}
			}
		} catch (IllegalArgumentException ex) {
			throw new ApiException(HttpStatus.FORBIDDEN, "INVALID_PREVIEW_PATH", ex.getMessage());
		}
		if (bytes == null) {
			throw ApiException.notFound();
		}
		return new PreviewAsset(bytes, resolveMediaType(targetPath));
	}

	public RunDiffView inspectRunDiff(AuthenticatedUser user, UUID companyId, UUID runId, boolean includePatch) {
		companies.requireOwner(user, companyId);
		TaskRun run = runs.findRuntimeRun(companyId, runId).orElseThrow(ApiException::notFound);
		String branchName = run.workspace() != null && !TextUtils.isBlank(run.workspace().runBranch())
			? run.workspace().runBranch()
			: "shiftwork/run/" + runId;
		String baseSha = run.workspace() != null ? run.workspace().baseCommitSha() : null;
		String headRef = run.workspace() != null && !TextUtils.isBlank(run.workspace().headCommitSha())
			? run.workspace().headCommitSha()
			: branchName;

		RunDiffInspection inspection = workspaceService.inspectBranchDiff(companyId, baseSha, headRef, includePatch);
		return new RunDiffView(
			runId,
			companyId,
			branchName,
			inspection.baseCommitSha(),
			inspection.headCommitSha(),
			inspection.diffStat(),
			inspection.commits(),
			inspection.patchText(),
			inspection.patchTruncated()
		);
	}

	private String resolveEntryPath(UUID companyId, UUID runId, String baseSha, String refOrBranch, String requested) {
		if (!TextUtils.isBlank(requested)) {
			try {
				byte[] found = workspaceService.readRunFile(companyId, runId, refOrBranch, requested.strip());
				if (found != null) return requested.strip().replaceFirst("^/+", "");
			} catch (IllegalArgumentException ex) {
				throw new ApiException(HttpStatus.FORBIDDEN, "INVALID_PREVIEW_PATH", ex.getMessage());
			}
		}
		for (String candidate : List.of("index.html", "dist/index.html", "public/index.html")) {
			try {
				if (workspaceService.readRunFile(companyId, runId, refOrBranch, candidate) != null) {
					return candidate;
				}
			} catch (RuntimeException ignored) {}
		}
		try {
			RunDiffInspection diff = workspaceService.inspectBranchDiff(companyId, baseSha, refOrBranch, false);
			for (var file : diff.diffStat().files()) {
				String path = file.path();
				if (path == null) continue;
				String lower = path.toLowerCase(Locale.ROOT);
				if ((lower.endsWith(".html") || lower.endsWith(".htm"))
					&& workspaceService.readRunFile(companyId, runId, refOrBranch, path) != null) {
					return path;
				}
			}
		} catch (RuntimeException ignored) {}
		return null;
	}

	private static MediaType resolveMediaType(String path) {
		String lower = path.toLowerCase(Locale.ROOT);
		int dot = lower.lastIndexOf('.');
		if (dot >= 0) {
			MediaType found = MIME_BY_EXT.get(lower.substring(dot));
			if (found != null) {
				return found;
			}
		}
		return MediaType.APPLICATION_OCTET_STREAM;
	}
}
