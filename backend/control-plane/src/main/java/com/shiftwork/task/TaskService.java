package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.database.repository.TaskRepository.Changes;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.domain.TaskStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TaskService {
	private final TaskRepository tasks;
	private final CompanyService companies;
	private final AgentService agents;
	private final ConnectionService connections;
	private final AuditService audit;

	TaskService(TaskRepository tasks, CompanyService companies, AgentService agents, ConnectionService connections,
		AuditService audit) {
		this.tasks = tasks;
		this.companies = companies;
		this.agents = agents;
		this.connections = connections;
		this.audit = audit;
	}

	List<Summary> list(AuthenticatedUser user, UUID company, TaskStatus status, UUID agent) {
		return list(user, company, status, agent, null);
	}

	public List<Summary> list(AuthenticatedUser user, UUID company, TaskStatus status, UUID agent, Integer limit) {
		companies.requireOwner(user, company);
		if (agent != null) agents.get(user, company, agent);
		return tasks.list(company, status, agent, limit);
	}

	Detail get(AuthenticatedUser user, UUID company, UUID id) {
		companies.requireOwner(user, company);
		return tasks.find(company, id, false).orElseThrow(ApiException::notFound);
	}

	@Transactional
	public Detail create(AuthenticatedUser user, UUID company, Changes input) {
		UUID actor = companies.requireOwner(user, company);
		validateAssignment(user, actor, company, input);
		validateDocuments(company, input.linkedDocIds());
		var saved = tasks.create(company, actor, input);
		audit.record(company, input.assignedAgentId(), null, actor, AuditAction.TASK_CREATED, "TASK",
			saved.summary().id(), "Created task");
		return saved;
	}

	@Transactional
	Detail update(AuthenticatedUser user, UUID company, UUID id, TaskController.Patch patch) {
		UUID actor = companies.requireOwner(user, company);
		var old = tasks.find(company, id, true).orElseThrow(ApiException::notFound);
		var next = patch.apply(old);
		validateAssignment(user, actor, company, next);
		validateDocuments(company, next.linkedDocIds());
		var saved = tasks.update(company, id, next);
		audit.record(company, next.assignedAgentId(), null, actor, AuditAction.TASK_UPDATED, "TASK", id, "Updated task");
		return saved;
	}

	private void validateDocuments(UUID company, List<UUID> ids) {
		if (ids == null) return;
		if (CollectionUtils.hasDuplicates(ids)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Document links must be unique");
		}
		if (!tasks.lockDocuments(company, ids)) throw ApiException.notFound();
	}

	private void validateAssignment(AuthenticatedUser user, UUID actor, UUID company, Changes input) {
		UUID responsible = input.assignedAgentId() == null ? actor
			: agents.get(user, company, input.assignedAgentId()).responsibleUserId();
		if (input.overrideConnectionId() != null
			&& connections.eligible(responsible, company, input.overrideConnectionId()).isEmpty()) {
			throw ApiException.notFound();
		}
	}
}
