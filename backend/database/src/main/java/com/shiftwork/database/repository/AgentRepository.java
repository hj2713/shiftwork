package com.shiftwork.database.repository;

import com.shiftwork.domain.*;
import com.shiftwork.domain.AgentProfile.Instruction;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentRepository extends ShiftworkRepository {
	List<AgentProfile> list(UUID company, AgentStatus status);
	Optional<AgentProfile> find(UUID company, UUID id, boolean lock);
	AgentProfile create(UUID owner, UUID company, AgentSettings settings, String root);
	AgentProfile update(UUID company, UUID id, AgentSettings settings);
	default AgentProfile update(UUID company, UUID id, AgentSettings settings, UUID reportsToAgentId, boolean updateManager) {
		return update(company, id, settings);
	}
	default void lockCompanyHierarchy(UUID companyId) {}
	default Optional<UUID> findManagerId(UUID companyId, UUID agentId) { return Optional.empty(); }
	default boolean existsInCompany(UUID companyId, UUID agentId) { return find(companyId, agentId, false).isPresent(); }
	default UUID companyForAgent(UUID agentId) { return null; }
	List<Instruction> instructions(UUID agent);
	Optional<Instruction> instruction(UUID agent, UUID file);
	Optional<Instruction> byName(UUID agent, String name);
	void clearRoot(UUID agent, UUID owner);
	Instruction saveFile(UUID agent, UUID id, UUID owner, String filename, String content, boolean root);
	void deleteFile(UUID agent, UUID file);
	default List<AgentProfile.InstructionRevision> instructionRevisions(UUID agentId, UUID fileId) { return List.of(); }
	default Optional<Instruction> restoreInstructionRevision(UUID agentId, UUID fileId, UUID revisionId, UUID owner) {
		return Optional.empty();
	}
}
