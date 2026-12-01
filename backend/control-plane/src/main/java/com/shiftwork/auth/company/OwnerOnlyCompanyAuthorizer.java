package com.shiftwork.auth.company;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.database.repository.CompanyRepository;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Current Phase 1/2 {@link CompanyAccessAuthorizer} enforcing strict single-owner isolation per company.
 */
@Component
public class OwnerOnlyCompanyAuthorizer implements CompanyAccessAuthorizer {

	private final CurrentUserService users;
	private final CompanyRepository companies;

	public OwnerOnlyCompanyAuthorizer(CurrentUserService users, CompanyRepository companies) {
		this.users = users;
		this.companies = companies;
	}

	@Override
	public UUID requireCompanyAccess(AuthenticatedUser user, UUID companyId) {
		if (user == null || companyId == null) {
			throw ApiException.notFound();
		}
		return users.findUserId(user)
			.filter(owner -> companies.findOwnedBy(companyId, owner).isPresent())
			.orElseThrow(ApiException::notFound);
	}
}
