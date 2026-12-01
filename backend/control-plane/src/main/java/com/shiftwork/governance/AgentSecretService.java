package com.shiftwork.governance;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.AgentSecretRepository;
import com.shiftwork.database.repository.AgentSecretRepository.SecretSummary;
import com.shiftwork.domain.ConnectionScope;
import com.shiftwork.security.SecretVaultService;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AgentSecretService {

	private static final Pattern ALIAS_PATTERN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{1,79}$");

	private final AgentSecretRepository repo;
	private final CompanyService companies;
	private final AgentService agents;
	private final SecretVaultService vault;
	private final AuditService audit;

	public AgentSecretService(AgentSecretRepository repo, CompanyService companies,
		AgentService agents, SecretVaultService vault, AuditService audit) {
		this.repo = repo;
		this.companies = companies;
		this.agents = agents;
		this.vault = vault;
		this.audit = audit;
	}

	public List<SecretSummary> list(AuthenticatedUser user, UUID companyId, UUID agentId) {
		UUID scoped = resolveScopedCompany(user, companyId, agentId);
		return repo.list(scoped, agentId);
	}

	@Transactional
	public SecretSummary bind(AuthenticatedUser user, UUID companyId, UUID agentId, String alias, String value) {
		UUID scoped = resolveScopedCompany(user, companyId, agentId);
		UUID ownerId = companies.requireOwner(user, scoped);
		String cleanAlias = alias == null ? "" : alias.strip();
		if (!ALIAS_PATTERN.matcher(cleanAlias).matches()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SECRET_ALIAS",
				"Secret alias must match ^[A-Za-z_][A-Za-z0-9_]{1,79}$");
		}
		if (value == null || value.isBlank() || value.length() > 16384 || value.chars().anyMatch(Character::isISOControl)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SECRET_VALUE", "A valid secret value is required");
		}
		if (!vault.configured()) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "VAULT_UNAVAILABLE", "Secret vault is unavailable");
		}
		var sealed = vault.encrypt(agentId, ConnectionScope.COMPANY_SHARED_ORG_API, scoped, value);
		String last4 = value.length() >= 4 ? value.substring(value.length() - 4) : value;
		SecretSummary saved = repo.upsert(scoped, agentId, ownerId, cleanAlias, sealed.ciphertext(), sealed.iv(), last4);
		audit.record(scoped, agentId, null, ownerId, "agent.secret_bound", "AGENT", agentId,
			"Bound agent secret alias " + cleanAlias);
		return saved;
	}

	@Transactional
	public void delete(AuthenticatedUser user, UUID companyId, UUID agentId, UUID secretId) {
		UUID scoped = resolveScopedCompany(user, companyId, agentId);
		UUID ownerId = companies.requireOwner(user, scoped);
		if (!repo.delete(scoped, agentId, secretId)) {
			throw ApiException.notFound();
		}
		audit.record(scoped, agentId, null, ownerId, "agent.secret_unbound", "AGENT", agentId,
			"Removed agent secret binding");
	}

	private UUID resolveScopedCompany(AuthenticatedUser user, UUID companyId, UUID agentId) {
		UUID resolved = companyId != null ? companyId : agents.companyForAgent(agentId);
		if (resolved == null) throw ApiException.notFound();
		agents.get(user, resolved, agentId);
		return resolved;
	}
}
