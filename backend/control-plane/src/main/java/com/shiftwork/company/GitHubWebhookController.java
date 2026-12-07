package com.shiftwork.company;

import com.shiftwork.api.ApiException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/webhooks/github")
public class GitHubWebhookController {

	private final GitHubAppService github;

	public GitHubWebhookController(GitHubAppService github) {
		this.github = github;
	}

	@PostMapping
	public Map<String, Object> receiveWebhook(
		@RequestHeader(value = "X-Hub-Signature-256", required = false) String signature256,
		@RequestHeader(value = "X-GitHub-Event", required = false) String eventType,
		@RequestBody String rawPayload
	) {
		if (!github.verifyWebhookSignature(signature256, rawPayload)) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_WEBHOOK_SIGNATURE",
				"Invalid GitHub webhook signature");
		}
		return github.handleWebhookEvent(eventType, rawPayload);
	}
}
