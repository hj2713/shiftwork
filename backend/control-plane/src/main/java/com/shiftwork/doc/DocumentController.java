package com.shiftwork.doc;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.DocumentRepository.Document;
import com.shiftwork.database.repository.DocumentRepository.Revision;
import com.shiftwork.database.repository.DocumentRepository.Summary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}/docs")
class DocumentController {
	private final DocumentService documents;

	DocumentController(DocumentService documents) {
		this.documents = documents;
	}

	record Create(@NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String title,
		@NotNull @Size(max = 262144) @Pattern(regexp = "[^\\x00]*") String content,
		UUID agentId, UUID sourceRunId) {}
	record Update(@Size(max = 200) @Pattern(regexp = "(?s)(?=.*\\S)[^\\x00]*") String title,
		@NotNull @Size(max = 262144) @Pattern(regexp = "[^\\x00]*") String content,
		UUID agentId, UUID sourceRunId) {}

	@GetMapping
	List<Summary> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return documents.list(user, companyId);
	}

	@PostMapping
	ResponseEntity<Document> create(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@Valid @RequestBody Create request) {
		Document document = documents.create(user, companyId, request.title(), request.content(),
			request.agentId(), request.sourceRunId());
		return ResponseEntity.created(URI.create("/api/companies/" + companyId + "/docs/" + document.id())).body(document);
	}

	@GetMapping("/{docId}")
	Document get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID docId) {
		return documents.get(user, companyId, docId);
	}

	@PatchMapping("/{docId}")
	Document update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID docId,
		@Valid @RequestBody Update request) {
		return documents.update(user, companyId, docId, request.title(), request.content(),
			request.agentId(), request.sourceRunId());
	}

	@GetMapping("/{docId}/revisions")
	List<Revision> revisions(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable UUID docId) {
		return documents.revisions(user, companyId, docId);
	}

	@PostMapping("/{docId}/restore/{revisionId}")
	Document restore(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable UUID docId, @PathVariable UUID revisionId) {
		return documents.restoreRevision(user, companyId, docId, revisionId);
	}
}
