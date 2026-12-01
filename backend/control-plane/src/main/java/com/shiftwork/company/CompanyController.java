package com.shiftwork.company;

import com.shiftwork.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/companies")
class CompanyController {

	private final CompanyService companies;

	CompanyController(CompanyService companies) {
		this.companies = companies;
	}

	@PostMapping
	ResponseEntity<CompanyProfile> create(@AuthenticationPrincipal AuthenticatedUser user,
		@Valid @RequestBody CompanyRequest request) {
		CompanyProfile company = companies.create(user, request.name(), request.goal());
		return ResponseEntity.created(URI.create("/api/companies/" + company.id())).body(company);
	}

	@GetMapping
	List<CompanyProfile> list(@AuthenticationPrincipal AuthenticatedUser user) {
		return companies.list(user);
	}

	@GetMapping("/{companyId}")
	ResponseEntity<CompanyWorkspace> get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return ResponseEntity.of(companies.open(user, companyId));
	}

	@PatchMapping("/{companyId}")
	ResponseEntity<CompanyProfile> update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@Valid @RequestBody CompanyRequest request) {
		return ResponseEntity.of(companies.update(user, companyId, request.name(), request.goal()));
	}

	@GetMapping("/{companyId}/members")
	List<com.shiftwork.database.repository.CompanyRepository.CompanyMember> members(
		@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return companies.listMembers(user, companyId);
	}

	record CompanyRequest(
		@NotBlank @Size(max = 120) @Pattern(regexp = "[^\\x00]*") String name,
		@Size(max = 4000) @Pattern(regexp = "[^\\x00]*") String goal) {
	}

}
