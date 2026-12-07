package com.shiftwork.company;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public interface GitHubApiClient {

	record PullRequestResult(long number, String htmlUrl, String state, String headSha) {}
	record MergeResult(boolean merged, String sha, String message) {}

	PullRequestResult createPullRequest(
		long installationId,
		String repoFullName,
		String title,
		String body,
		String headBranch,
		String baseBranch
	);

	MergeResult mergePullRequest(
		long installationId,
		String repoFullName,
		long prNumber,
		String commitTitle,
		String expectedHeadSha
	);

	@Component
	class HttpGitHubApiClient implements GitHubApiClient {

		private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(10))
			.build();
		private final JsonMapper json;

		public HttpGitHubApiClient(JsonMapper json) {
			this.json = json;
		}

		@Override
		public PullRequestResult createPullRequest(
			long installationId,
			String repoFullName,
			String title,
			String body,
			String headBranch,
			String baseBranch
		) {
			String token = System.getenv("SHIFTWORK_GITHUB_TOKEN");
			if (token == null || token.isBlank()) {
				throw new IllegalStateException("GitHub App installation token is not configured in environment");
			}
			try {
				String payload = json.writeValueAsString(Map.of(
					"title", title,
					"body", body == null ? "" : body,
					"head", headBranch,
					"base", baseBranch
				));
				HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create("https://api.github.com/repos/" + repoFullName + "/pulls"))
					.header("Authorization", "Bearer " + token)
					.header("Accept", "application/vnd.github+json")
					.header("X-GitHub-Api-Version", "2022-11-28")
					.POST(HttpRequest.BodyPublishers.ofString(payload))
					.build();
				HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
				if (res.statusCode() < 200 || res.statusCode() >= 300) {
					throw new IllegalStateException("GitHub createPullRequest failed (" + res.statusCode() + "): " + res.body());
				}
				JsonNode node = json.readTree(res.body());
				return new PullRequestResult(
					node.path("number").asLong(),
					node.path("html_url").asString(""),
					node.path("state").asString("open"),
					node.path("head").path("sha").asString("")
				);
			} catch (Exception e) {
				throw new IllegalStateException("GitHub PR creation failed: " + e.getMessage(), e);
			}
		}

		@Override
		public MergeResult mergePullRequest(
			long installationId,
			String repoFullName,
			long prNumber,
			String commitTitle,
			String expectedHeadSha
		) {
			String token = System.getenv("SHIFTWORK_GITHUB_TOKEN");
			if (token == null || token.isBlank()) {
				throw new IllegalStateException("GitHub App installation token is not configured in environment");
			}
			try {
				Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
				bodyMap.put("commit_title", commitTitle);
				if (expectedHeadSha != null && !expectedHeadSha.isBlank()) {
					bodyMap.put("sha", expectedHeadSha);
				}
				HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create("https://api.github.com/repos/" + repoFullName + "/pulls/" + prNumber + "/merge"))
					.header("Authorization", "Bearer " + token)
					.header("Accept", "application/vnd.github+json")
					.header("X-GitHub-Api-Version", "2022-11-28")
					.PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(bodyMap)))
					.build();
				HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
				if (res.statusCode() < 200 || res.statusCode() >= 300) {
					throw new IllegalStateException("GitHub mergePullRequest failed (" + res.statusCode() + "): " + res.body());
				}
				JsonNode node = json.readTree(res.body());
				return new MergeResult(
					node.path("merged").asBoolean(false),
					node.path("sha").asString(""),
					node.path("message").asString("Merged")
				);
			} catch (Exception e) {
				throw new IllegalStateException("GitHub PR merge failed: " + e.getMessage(), e);
			}
		}
	}
}
