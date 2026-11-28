package com.shiftwork.company;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.database.CompanyRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class CompanyService {

	private final CurrentUserService users;
	private final CompanyRepository companies;

	CompanyService(CurrentUserService users, CompanyRepository companies) {
		this.users = users;
		this.companies = companies;
	}

	CompanyProfile create(AuthenticatedUser user, String name, String goal) {
		UUID ownerId = users.resolveOrCreateUserId(user);
		return toProfile(companies.createOwnedCompany(ownerId, name.strip(), normalizeGoal(goal)));
	}

	List<CompanyProfile> list(AuthenticatedUser user) {
		return users.findUserId(user)
			.map(ownerId -> companies.listOwnedBy(ownerId).stream().map(CompanyService::toProfile).toList())
			.orElseGet(List::of);
	}

	Optional<CompanyProfile> find(AuthenticatedUser user, UUID companyId) {
		return users.findUserId(user)
			.flatMap(ownerId -> companies.findOwnedBy(companyId, ownerId))
			.map(CompanyService::toProfile);
	}

	Optional<CompanyWorkspace> open(AuthenticatedUser user, UUID companyId) {
		return find(user, companyId).map(CompanyWorkspace::from);
	}

	Optional<CompanyProfile> update(AuthenticatedUser user, UUID companyId, String name, String goal) {
		return users.findUserId(user)
			.flatMap(ownerId -> companies.updateOwnedBy(companyId, ownerId, name.strip(), normalizeGoal(goal)))
			.map(CompanyService::toProfile);
	}

	private static String normalizeGoal(String goal) {
		return goal == null || goal.isBlank() ? null : goal.strip();
	}

	private static CompanyProfile toProfile(CompanyRepository.Company company) {
		return new CompanyProfile(company.id(), company.name(), company.goal(), company.createdAt());
	}

}
