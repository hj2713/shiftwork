package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.database.repository.DocumentRepository;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.doc.DocumentService;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskPhase4Models.TaskFieldSchemaEntry;
import com.shiftwork.domain.TaskPhase4Models.TaskTriageSuggestion;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * Generates non-destructive AI triage drafts for incomplete tasks (typically in {@code BACKLOG})
 * so humans can fill missing acceptance criteria, docs, custom fields, and assignees in one click.
 */
@Service
public class TaskTriageService {

	private final TaskService tasks;
	private final TaskTypeService taskTypes;
	private final AgentService agents;
	private final DocumentService documents;

	TaskTriageService(TaskService tasks, TaskTypeService taskTypes, AgentService agents, DocumentService documents) {
		this.tasks = tasks;
		this.taskTypes = taskTypes;
		this.agents = agents;
		this.documents = documents;
	}

	public TaskTriageSuggestion suggest(AuthenticatedUser user, UUID companyId, UUID taskId) {
		Detail task = tasks.get(user, companyId, taskId, false);
		List<TaskTypeDefinition> availableTypes = taskTypes.runtimeList(companyId, false);
		String currentTypeKey = task.summary().taskTypeKey();
		String suggestedTypeKey = inferTaskTypeKey(task.summary().title(), task.description(), currentTypeKey, availableTypes);
		TaskTypeDefinition resolvedType = availableTypes.stream()
			.filter(t -> t.key().equalsIgnoreCase(suggestedTypeKey))
			.findFirst()
			.orElseGet(() -> taskTypes.resolveExistingOrDefault(companyId, task.summary().taskTypeId(), currentTypeKey));

		List<AgentProfile> companyAgents = agents.runtimeList(companyId, AgentStatus.ACTIVE);
		AgentProfile suggestedAgent = task.summary().assignedAgentId() != null || task.summary().assigneeUserId() != null
			? null
			: pickBestAgent(task.summary().title(), task.description(), resolvedType.key(), companyAgents);

		List<UUID> suggestedDocIds = suggestRelevantDocs(companyId, task);
		String suggestedCriteria = TextUtils.isBlank(task.acceptanceCriteria())
			? draftAcceptanceCriteria(task.summary().title(), resolvedType.key(), suggestedDocIds.size())
			: null;
		String suggestedDescription = TextUtils.isBlank(task.description())
			? "Work scope for \"" + task.summary().title() + "\" (" + resolvedType.name() + ")."
			: null;
		TaskPriority suggestedPriority = inferPriority(task.summary().title(), task.description(), task.summary().priority());

		Map<String, Object> suggestedCustomFields = new LinkedHashMap<>();
		Map<String, Object> currentCustom = task.customFields() == null ? Map.of() : task.customFields();
		for (TaskFieldSchemaEntry field : resolvedType.fieldSchema()) {
			if (currentCustom.containsKey(field.key())) continue;
			if (field.requiredAt() == TaskFieldRequiredAt.NEVER && field.defaultValue() == null) continue;
			Object drafted = draftCustomFieldValue(field, task.summary().title(), resolvedType.key());
			if (drafted != null) {
				suggestedCustomFields.put(field.key(), drafted);
			}
		}

		List<String> reasons = new ArrayList<>();
		if (!Objects.equals(currentTypeKey, resolvedType.key())) {
			reasons.add("Matched task type " + resolvedType.key());
		}
		if (suggestedAgent != null) {
			reasons.add("Recommended " + suggestedAgent.settings().name() + " (" + suggestedAgent.settings().roleType().name() + ")");
		}
		if (!suggestedDocIds.isEmpty() && task.linkedDocIds().isEmpty()) {
			reasons.add("Found " + suggestedDocIds.size() + " relevant company doc(s)");
		}
		if (suggestedCriteria != null) {
			reasons.add("Drafted acceptance checklist");
		}
		if (!suggestedCustomFields.isEmpty()) {
			reasons.add("Pre-filled " + suggestedCustomFields.size() + " required schema field(s)");
		}
		String rationale = reasons.isEmpty()
			? "Task already contains complete triage metadata."
			: String.join("; ", reasons) + ".";

		return new TaskTriageSuggestion(
			suggestedCriteria,
			suggestedDescription,
			suggestedPriority,
			resolvedType.key(),
			suggestedAgent != null ? TaskAssigneeType.AGENT : null,
			suggestedAgent != null ? suggestedAgent.id() : null,
			null,
			suggestedDocIds,
			suggestedCustomFields,
			rationale
		);
	}

	private static String inferTaskTypeKey(String title, String description, String currentKey,
		List<TaskTypeDefinition> available) {
		if (currentKey != null && !"GENERAL".equalsIgnoreCase(currentKey)) {
			return currentKey;
		}
		Set<String> keys = new HashSet<>();
		for (TaskTypeDefinition def : available) keys.add(def.key().toUpperCase(Locale.ROOT));
		String text = ((title == null ? "" : title) + " " + (description == null ? "" : description)).toLowerCase(Locale.ROOT);
		if (keys.contains("BUG") && containsAny(text, "bug", "error", "crash", "broken", "fix", "500", "exception", "regression", "fail")) {
			return "BUG";
		}
		if (keys.contains("RESEARCH") && containsAny(text, "research", "investigate", "compare", "audit", "benchmark", "explore", "analysis")) {
			return "RESEARCH";
		}
		if (keys.contains("REVIEW") && containsAny(text, "review", "sign-off", "signoff", "verify", "qa", "approve")) {
			return "REVIEW";
		}
		if (keys.contains("CODE_CHANGE") && containsAny(text, "implement", "build", "endpoint", "api", "refactor", "component", "migration", "code")) {
			return "CODE_CHANGE";
		}
		return currentKey == null ? "GENERAL" : currentKey;
	}

	private static AgentProfile pickBestAgent(String title, String description, String typeKey, List<AgentProfile> agents) {
		if (agents.isEmpty()) return null;
		String text = ((title == null ? "" : title) + " " + (description == null ? "" : description)).toLowerCase(Locale.ROOT);
		AgentSettings.Role preferredRole = switch (typeKey) {
			case "BUG", "CODE_CHANGE" -> AgentSettings.Role.ENGINEER;
			case "RESEARCH" -> AgentSettings.Role.RESEARCHER;
			case "REVIEW" -> AgentSettings.Role.LEAD;
			default -> containsAny(text, "doc", "write", "copy", "blog", "draft") ? AgentSettings.Role.WRITER
				: containsAny(text, "deploy", "infra", "ci", "ops", "docker") ? AgentSettings.Role.OPS
				: AgentSettings.Role.ENGINEER;
		};
		return agents.stream()
			.max(Comparator.comparingInt(a -> scoreAgent(a, preferredRole, text)))
			.orElse(null);
	}

	private static int scoreAgent(AgentProfile agent, AgentSettings.Role preferredRole, String text) {
		int score = 0;
		AgentSettings s = agent.settings();
		if (s.roleType() == preferredRole) score += 10;
		else if (s.roleType() == AgentSettings.Role.LEAD) score += 4;
		else if (s.roleType() == AgentSettings.Role.GENERAL) score += 2;
		String meta = ((s.jobTitle() == null ? "" : s.jobTitle()) + " " + (s.description() == null ? "" : s.description()))
			.toLowerCase(Locale.ROOT);
		for (String token : text.split("[^a-z0-9]+")) {
			if (token.length() >= 4 && meta.contains(token)) {
				score += 3;
			}
		}
		return score;
	}

	private List<UUID> suggestRelevantDocs(UUID companyId, Detail task) {
		if (!task.linkedDocIds().isEmpty()) return List.of();
		List<DocumentRepository.Summary> docs = documents.runtimeList(companyId);
		if (docs.isEmpty()) return List.of();
		Set<String> tokens = new HashSet<>();
		String combined = ((task.summary().title() == null ? "" : task.summary().title())
			+ " " + (task.description() == null ? "" : task.description())).toLowerCase(Locale.ROOT);
		for (String part : combined.split("[^a-z0-9]+")) {
			if (part.length() >= 3) tokens.add(part);
		}
		List<UUID> matches = new ArrayList<>();
		for (DocumentRepository.Summary doc : docs) {
			String docText = (doc.title() + " " + doc.slug()).toLowerCase(Locale.ROOT);
			for (String tok : tokens) {
				if (docText.contains(tok)) {
					matches.add(doc.id());
					break;
				}
			}
			if (matches.size() >= 3) break;
		}
		return List.copyOf(matches);
	}

	private static String draftAcceptanceCriteria(String title, String typeKey, int linkedDocs) {
		String cleanTitle = TextUtils.defaultIfBlank(title, "task deliverable");
		String docNote = linkedDocs > 0 ? "- [ ] Cross-check implementation against linked company document(s)\n" : "";
		return switch (typeKey) {
			case "BUG" -> "- [ ] Reproduce the reported issue on a clean branch\n"
				+ "- [ ] Fix root cause for: " + cleanTitle + "\n"
				+ docNote
				+ "- [ ] Add regression test covering the fixed path and pass suite checks";
			case "RESEARCH" -> "- [ ] Summarize verified findings with source links for: " + cleanTitle + "\n"
				+ docNote
				+ "- [ ] Highlight trade-offs, open risks, and recommended next actions";
			case "REVIEW" -> "- [ ] Inspect diff, work products, and test evidence against contract\n"
				+ "- [ ] Record explicit APPROVED or CHANGES_REQUESTED sign-off with rationale";
			default -> "- [ ] Complete deliverable for: " + cleanTitle + "\n"
				+ docNote
				+ "- [ ] Verify automated checks pass cleanly with no regressions";
		};
	}

	private static Object draftCustomFieldValue(TaskFieldSchemaEntry field, String title, String typeKey) {
		if (field.defaultValue() != null) return field.defaultValue();
		return switch (field.type()) {
			case BOOLEAN -> Boolean.FALSE;
			case NUMBER -> 1;
			case URL -> "https://example.invalid/reference";
			case SELECT -> field.options().isEmpty() ? null : field.options().getFirst();
			case MULTI_SELECT -> field.options().isEmpty() ? null : List.of(field.options().getFirst());
			case TEXT -> switch (field.key()) {
				case "target_repo_area" -> "backend/ & ui/";
				default -> "Pending confirmation for " + TextUtils.defaultIfBlank(title, typeKey);
			};
			case MARKDOWN -> switch (field.key()) {
				case "repro_steps" -> "1. Navigate to affected workflow\n2. Observe issue described in \""
					+ TextUtils.defaultIfBlank(title, "ticket") + "\"\n3. Verify expected vs actual output";
				default -> "Scope details to confirm for " + TextUtils.defaultIfBlank(title, typeKey);
			};
		};
	}

	private static TaskPriority inferPriority(String title, String description, TaskPriority current) {
		if (current != null && current != TaskPriority.MEDIUM) return current;
		String text = ((title == null ? "" : title) + " " + (description == null ? "" : description)).toLowerCase(Locale.ROOT);
		if (containsAny(text, "outage", "critical", "urgent", "security", "prod down", "data loss")) {
			return TaskPriority.URGENT;
		}
		if (containsAny(text, "crash", "blocking", "500", "high priority", "broken")) {
			return TaskPriority.HIGH;
		}
		return current;
	}

	private static boolean containsAny(String haystack, String... needles) {
		for (String n : needles) {
			if (haystack.contains(n)) return true;
		}
		return false;
	}
}
