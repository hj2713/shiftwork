package com.shiftwork.governance;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.AgentMemoryRepository;
import com.shiftwork.database.repository.AgentMemoryRepository.MemoryEntry;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AgentMemoryService {

	private final AgentMemoryRepository repo;
	private final CompanyService companies;
	private final AgentService agents;
	private final AuditService audit;

	public AgentMemoryService(AgentMemoryRepository repo, CompanyService companies,
		AgentService agents, AuditService audit) {
		this.repo = repo;
		this.companies = companies;
		this.agents = agents;
		this.audit = audit;
	}

	public List<MemoryEntry> list(AuthenticatedUser user, UUID companyId, UUID agentId) {
		UUID scoped = resolveScopedCompany(user, companyId, agentId);
		return repo.list(scoped, agentId);
	}

	public List<MemoryEntry> runtimeMemories(UUID companyId, UUID agentId) {
		return repo.list(companyId, agentId);
	}

	@Transactional
	public MemoryEntry upsert(AuthenticatedUser user, UUID companyId, UUID agentId, String memoryKey, String content) {
		UUID scoped = resolveScopedCompany(user, companyId, agentId);
		UUID ownerId = companies.requireOwner(user, scoped);
		String cleanKey = validateKey(memoryKey);
		if (content == null || content.length() > 65536 || content.indexOf(0) >= 0) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid working memory content");
		}
		MemoryEntry saved = repo.upsert(scoped, agentId, cleanKey, content, ownerId);
		audit.record(scoped, agentId, null, ownerId, "agent.memory_updated", "AGENT", agentId,
			"Updated agent memory key " + cleanKey);
		return saved;
	}

	@Transactional
	public void delete(AuthenticatedUser user, UUID companyId, UUID agentId, String memoryKey) {
		UUID scoped = resolveScopedCompany(user, companyId, agentId);
		UUID ownerId = companies.requireOwner(user, scoped);
		String cleanKey = validateKey(memoryKey);
		if (!repo.delete(scoped, agentId, cleanKey)) {
			throw ApiException.notFound();
		}
		audit.record(scoped, agentId, null, ownerId, "agent.memory_deleted", "AGENT", agentId,
			"Deleted agent memory key " + cleanKey);
	}

	@Transactional
	public void deleteById(AuthenticatedUser user, UUID companyId, UUID agentId, UUID entryId) {
		UUID scoped = resolveScopedCompany(user, companyId, agentId);
		UUID ownerId = companies.requireOwner(user, scoped);
		if (entryId == null || !repo.deleteById(scoped, agentId, entryId)) {
			throw ApiException.notFound();
		}
		audit.record(scoped, agentId, null, ownerId, "agent.memory_deleted", "AGENT", agentId,
			"Deleted agent memory entry " + entryId);
	}

	private UUID resolveScopedCompany(AuthenticatedUser user, UUID companyId, UUID agentId) {
		UUID resolved = companyId != null ? companyId : agents.companyForAgent(agentId);
		if (resolved == null) throw ApiException.notFound();
		agents.get(user, resolved, agentId);
		return resolved;
	}

	private static String validateKey(String key) {
		if (key == null) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Memory key is required");
		String clean = key.strip();
		if (clean.isEmpty() || clean.length() > 120 || clean.indexOf(0) >= 0) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid memory key");
		}
		return clean;
	}
}
