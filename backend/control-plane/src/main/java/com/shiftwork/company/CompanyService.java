package com.shiftwork.company;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.auth.company.CompanyAccessAuthorizer;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.database.repository.CompanyRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class CompanyService {

	private final CurrentUserService users;
	private final CompanyRepository companies;
	private final CompanyAccessAuthorizer authorizer;
	private final CompanyWorkspaceService workspaceService;

	@Autowired
	public CompanyService(CurrentUserService users, CompanyRepository companies, CompanyAccessAuthorizer authorizer,
		org.springframework.beans.factory.ObjectProvider<CompanyWorkspaceService> workspaceServiceProvider) {
		this.users = users;
		this.companies = companies;
		this.authorizer = authorizer;
		this.workspaceService = workspaceServiceProvider == null ? null : workspaceServiceProvider.getIfAvailable();
	}

	public CompanyService(CurrentUserService users, CompanyRepository companies, CompanyAccessAuthorizer authorizer) {
		this(users, companies, authorizer, null);
	}

	CompanyService(CurrentUserService users, CompanyRepository companies) {
		this(users, companies, new com.shiftwork.auth.company.OwnerOnlyCompanyAuthorizer(users, companies), null);
	}

	public UUID requireOwner(AuthenticatedUser user, UUID companyId) {
		return authorizer.requireCompanyAccess(user, companyId);
	}

	public UUID requireOwnerOrCurrentUserId(AuthenticatedUser user, UUID companyId) {
		if (companyId != null) return requireOwner(user, companyId);
		return users.findUserId(user).orElseThrow(com.shiftwork.api.ApiException::notFound);
	}

	public boolean isEmergencyPaused(UUID companyId) {
		return companies.isEmergencyPaused(companyId);
	}

	public void requireNotEmergencyPaused(UUID companyId) {
		if (companies.isEmergencyPaused(companyId)) {
			throw com.shiftwork.api.ApiException.conflict("COMPANY_EMERGENCY_PAUSED",
				"Company is emergency paused. Resume company operations before starting new runs.");
		}
	}

	public CompanyRepository.EmergencyPauseState getEmergencyPause(AuthenticatedUser user, UUID companyId) {
		UUID ownerId = requireOwner(user, companyId);
		return companies.findEmergencyPause(companyId, ownerId)
			.orElseThrow(com.shiftwork.api.ApiException::notFound);
	}

	public CompanyRepository.EmergencyPauseState setEmergencyPause(UUID ownerId, UUID companyId, boolean paused, String reason) {
		return companies.setEmergencyPause(companyId, ownerId, paused, TextUtils.stripToNull(reason))
			.orElseThrow(com.shiftwork.api.ApiException::notFound);
	}

	CompanyProfile create(AuthenticatedUser user, String name, String goal) {
		UUID ownerId = users.resolveOrCreateUserId(user);
		var created = companies.createOwnedCompany(ownerId, name.strip(), TextUtils.stripToNull(goal));
		if (workspaceService != null) {
			workspaceService.ensureInitializedBestEffort(created.id(), created.name());
		}
		return toProfile(created);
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
		return users.findUserId(user).flatMap(owner -> companies.openOwnedBy(companyId, owner))
			.map(workspace -> {
				var company = workspace.company();
				var status = workspaceService == null ? null
					: workspaceService.ensureInitializedStatus(company.id(), company.name());
				return new CompanyWorkspace(company.id(), company.name(), company.goal(), company.createdAt(),
					new CompanyWorkspace.Summary(workspace.agentCount(), workspace.taskCount(), workspace.documentCount()),
					company.emergencyPausedAt(), company.emergencyPausedReason(), status);
			});
	}

	public Optional<CompanyProfile> update(AuthenticatedUser user, UUID companyId, String name, String goal) {
		return users.findUserId(user)
			.flatMap(ownerId -> companies.updateOwnedBy(companyId, ownerId, name.strip(), TextUtils.stripToNull(goal)))
			.map(CompanyService::toProfile);
	}

	public List<CompanyRepository.CompanyMember> listMembers(AuthenticatedUser user, UUID companyId) {
		requireOwner(user, companyId);
		return companies.listMembers(companyId);
	}

	public List<CompanyRepository.CompanyMember> runtimeListMembers(UUID companyId) {
		return companies.listMembers(companyId);
	}

	public boolean isMember(UUID companyId, UUID userId) {
		return companies.isMember(companyId, userId);
	}

	private static CompanyProfile toProfile(CompanyRepository.Company company) {
		return new CompanyProfile(company.id(), company.name(), company.goal(), company.createdAt(),
			company.emergencyPausedAt(), company.emergencyPausedReason());
	}
}
