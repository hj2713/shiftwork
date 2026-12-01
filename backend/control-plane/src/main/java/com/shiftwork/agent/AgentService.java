package com.shiftwork.agent;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.agent.AgentAuthorizationPolicy;
import com.shiftwork.auth.agent.DefaultAgentAuthorizationPolicy;
import com.shiftwork.company.CompanyService;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.database.repository.AgentRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.AgentProfile.Instruction;
import com.shiftwork.domain.AgentProfile.InstructionRevision;
import com.shiftwork.task.TaskClarificationService;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ObjectNode;

@Service
public class AgentService {
	private final AgentRepository agents;
	private final CompanyService companies;
	private final AgentAuthorizationPolicy authPolicy;
	private final AgentSettingsInput inputs;
	private final AuditService audit;
	private final ObjectProvider<TaskClarificationService> clarificationServiceProvider;

	@Autowired
	AgentService(AgentRepository agents, CompanyService companies, AgentAuthorizationPolicy authPolicy,
		AgentSettingsInput inputs, AuditService audit,
		ObjectProvider<TaskClarificationService> clarificationServiceProvider) {
		this.agents = agents;
		this.companies = companies;
		this.authPolicy = authPolicy;
		this.inputs = inputs;
		this.audit = audit;
		this.clarificationServiceProvider = clarificationServiceProvider;
	}

	AgentService(AgentRepository agents, CompanyService companies, AgentAuthorizationPolicy authPolicy,
		AgentSettingsInput inputs, AuditService audit) {
		this(agents, companies, authPolicy, inputs, audit, null);
	}

	AgentService(AgentRepository agents, CompanyService companies, ConnectionService connections,
		AgentSettingsInput inputs, AuditService audit) {
		this(agents, companies, new DefaultAgentAuthorizationPolicy(connections), inputs, audit, null);
	}

	public AgentProfile get(AuthenticatedUser user, UUID company, UUID id) {
		companies.requireOwner(user, company);
		return find(company, id, false);
	}

	/** Loads a company-scoped agent for an already authorized internal run or schedule. */
	public AgentProfile runtimeAgent(UUID company, UUID id) {
		return find(company, id, false);
	}

	/** Acquires a row-level lock on the company-scoped agent inside an active transaction. */
	public AgentProfile lockRuntimeAgent(UUID company, UUID id) {
		return find(company, id, true);
	}

	public UUID companyForAgent(UUID agentId) {
		return agents.companyForAgent(agentId);
	}

	private AgentProfile find(UUID company, UUID id, boolean lock) {
		return agents.find(company, id, lock).orElseThrow(ApiException::notFound);
	}

	public List<AgentProfile> list(AuthenticatedUser user, UUID company, AgentStatus status) {
		companies.requireOwner(user, company);
		return agents.list(company, status);
	}

	public List<AgentProfile> runtimeList(UUID company, AgentStatus status) {
		return agents.list(company, status);
	}

	private void validateAllowedAssignees(UUID company, AgentSettings settings) {
		for (UUID targetId : settings.permissions().allowedAssigneeAgentIds()) {
			if (targetId == null || !agents.existsInCompany(company, targetId)) {
				throw ApiException.invalid("INVALID_ASSIGNEE_SCOPE",
					"allowedAssigneeAgentIds entries must belong to the same company");
			}
		}
	}

	@Transactional
	AgentProfile create(AuthenticatedUser user, UUID company, ObjectNode input) {
		var changes = input.deepCopy();
		var instructions = changes.remove("rootInstructions");
		var managerNode = changes.remove("reportsToAgentId");
		if (instructions != null && !instructions.isNull()
			&& (!instructions.isString() || instructions.asString().length() > 262144 || instructions.asString().indexOf(0) >= 0)) {
			throw AgentSettingsInput.invalid();
		}
		if (!changes.hasNonNull("name") || !changes.hasNonNull("jobTitle")) throw AgentSettingsInput.invalid();
		var settings = inputs.apply(AgentSettings.defaults("Agent", "Agent"), changes);
		UUID owner = companies.requireOwner(user, company);
		authPolicy.validateSettingsBindings(owner, company, settings);
		validateAllowedAssignees(company, settings);
		UUID managerId = parseManagerId(managerNode);
		if (managerId != null) {
			agents.lockCompanyHierarchy(company);
			validateManager(company, null, managerId);
		}
		var saved = agents.create(owner, company, settings,
			instructions == null || instructions.isNull() ? "" : instructions.asString());
		if (managerId != null) {
			saved = agents.update(company, saved.id(), settings, managerId, true);
		}
		audit.record(company, saved.id(), null, owner, AuditAction.AGENT_CREATED, "AGENT", saved.id(), "Created agent");
		return saved;
	}

	@Transactional
	AgentProfile update(AuthenticatedUser user, UUID company, UUID id, ObjectNode changes) {
		UUID owner = companies.requireOwner(user, company);
		var patch = changes.deepCopy();
		boolean updateManager = patch.has("reportsToAgentId");
		UUID managerId = updateManager ? parseManagerId(patch.remove("reportsToAgentId")) : null;
		if (updateManager) {
			agents.lockCompanyHierarchy(company);
			if (managerId != null) {
				validateManager(company, id, managerId);
			}
		}
		var current = find(company, id, true);
		var settings = inputs.apply(current.settings(), patch);
		authPolicy.validateSettingsBindings(current.responsibleUserId(), company, settings);
		validateAllowedAssignees(company, settings);
		var saved = agents.update(company, id, settings, managerId, updateManager);
		String event = AuditAction.AGENT_UPDATED;
		if (settings.status() != current.settings().status()) {
			if (settings.status() == AgentStatus.PAUSED) event = AuditAction.AGENT_PAUSED;
			if (settings.status() == AgentStatus.ACTIVE) event = AuditAction.AGENT_RESUMED;
			if (settings.status() == AgentStatus.PAUSED || settings.status() == AgentStatus.ARCHIVED) {
				TaskClarificationService clarService = clarificationServiceProvider == null
					? null : clarificationServiceProvider.getIfAvailable();
				if (clarService != null) {
					clarService.escalateForUnavailableAgent(company, id,
						"Agent " + settings.name() + " became " + settings.status().name());
				}
			}
		}
		audit.record(company, id, null, owner, event, "AGENT", id, "Changed agent settings");
		return saved;
	}

	private static UUID parseManagerId(tools.jackson.databind.JsonNode node) {
		if (node == null || node.isNull()) return null;
		if (!node.isString()) throw AgentSettingsInput.invalid();
		String raw = node.asString().strip();
		if (raw.isEmpty()) return null;
		try {
			return UUID.fromString(raw);
		} catch (IllegalArgumentException ex) {
			throw AgentSettingsInput.invalid();
		}
	}

	private void validateManager(UUID company, UUID agentId, UUID managerId) {
		if (agentId != null && agentId.equals(managerId)) {
			throw ApiException.invalid("ORG_HIERARCHY_CYCLE_DETECTED", "An agent cannot report to itself.");
		}
		if (!agents.existsInCompany(company, managerId)) {
			throw ApiException.notFound();
		}
		UUID cursor = managerId;
		for (int depth = 1; depth <= 32; depth++) {
			UUID parent = agents.findManagerId(company, cursor).orElse(null);
			if (parent == null) return;
			if (agentId != null && agentId.equals(parent)) {
				throw ApiException.invalid("ORG_HIERARCHY_CYCLE_DETECTED", "Manager assignment would create a reporting cycle.");
			}
			cursor = parent;
		}
		throw ApiException.invalid("ORG_HIERARCHY_CYCLE_DETECTED", "Reporting hierarchy exceeds maximum depth of 32.");
	}

	List<Instruction> instructions(AuthenticatedUser user, UUID company, UUID id) {
		get(user, company, id);
		return agents.instructions(id);
	}

	/** Loads instruction files for an already authorized internal run. */
	public List<Instruction> runtimeInstructions(UUID agentId) {
		return agents.instructions(agentId);
	}

	enum FileMode { CREATE, UPSERT, EDIT }

	@Transactional
	Instruction saveFile(AuthenticatedUser user, UUID company, UUID agent, UUID file, String filename, String content,
		Boolean root, FileMode mode) {
		UUID owner = companies.requireOwner(user, company);
		find(company, agent, true);
		Instruction old = mode == FileMode.EDIT ? agents.instruction(agent, file).orElseThrow(ApiException::notFound) : null;
		if (filename == null && old != null) filename = old.filename();
		if (filename == null || filename.isBlank() || filename.contains("/") || filename.contains("\\")
			|| filename.equals(".") || filename.equals("..")) {
			throw AgentSettingsInput.invalid();
		}
		var sameName = agents.byName(agent, filename);
		if (sameName.isPresent()) {
			if (mode == FileMode.CREATE || mode == FileMode.EDIT && !sameName.get().id().equals(file)) {
				throw ApiException.conflict("INSTRUCTION_FILENAME_EXISTS", "An instruction file already has this name");
			}
			old = sameName.get();
		}
		if (content == null && (mode != FileMode.EDIT || old == null)) throw AgentSettingsInput.invalid();
		boolean wasRoot = old != null && old.isRoot();
		if (wasRoot && Boolean.FALSE.equals(root)) throw rootConflict();
		boolean newRoot = root == null ? wasRoot : root;
		if (newRoot && !wasRoot) agents.clearRoot(agent, owner);
		return agents.saveFile(agent, old == null ? null : old.id(), owner, filename,
			content == null ? old.content() : content, newRoot);
	}

	@Transactional
	void deleteFile(AuthenticatedUser user, UUID company, UUID agent, UUID file) {
		companies.requireOwner(user, company);
		find(company, agent, true);
		if (agents.instruction(agent, file).orElseThrow(ApiException::notFound).isRoot()) throw rootConflict();
		agents.deleteFile(agent, file);
	}

	List<InstructionRevision> instructionRevisions(AuthenticatedUser user, UUID company, UUID agent, UUID fileId) {
		get(user, company, agent);
		agents.instruction(agent, fileId).orElseThrow(ApiException::notFound);
		return agents.instructionRevisions(agent, fileId);
	}

	@Transactional
	Instruction restoreInstructionRevision(AuthenticatedUser user, UUID company, UUID agent, UUID fileId, UUID revisionId) {
		UUID owner = companies.requireOwner(user, company);
		find(company, agent, true);
		Instruction restored = agents.restoreInstructionRevision(agent, fileId, revisionId, owner)
			.orElseThrow(ApiException::notFound);
		audit.record(company, agent, null, owner, "instruction.restored", "AGENT", fileId,
			"Restored instruction revision to version " + restored.version());
		return restored;
	}

	private static ApiException rootConflict() {
		return ApiException.conflict("CANNOT_DELETE_ROOT_INSTRUCTION", "Select another root instruction first");
	}
}
