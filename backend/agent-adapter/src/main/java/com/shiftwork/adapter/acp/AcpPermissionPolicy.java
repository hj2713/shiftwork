package com.shiftwork.adapter.acp;

import com.shiftwork.adapter.core.AgentRuntimeAdapter.ToolPermission;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Evaluates ACP {@code session/request_permission} requests against the assigned worktree root
 * and Shiftwork agent tool policy: auto-allows safe worktree reads/edits, hard-blocks out-of-worktree
 * path escapes, and escalates shell/external/privileged actions through Shiftwork approvals.
 */
public final class AcpPermissionPolicy {

	public enum Decision {
		AUTO_ALLOW,
		DENY_OUT_OF_WORKTREE,
		ESCALATE_APPROVAL
	}

	public record PermissionEvaluation(
		Decision decision,
		String toolName,
		String category,
		String reason,
		List<String> paths
	) {}

	private static final Set<String> SAFE_READ_TOOLS = Set.of(
		"read", "read_file", "view_file", "list_dir", "list_files", "glob", "grep", "search",
		"ripgrep", "find_files", "git_status", "git_diff", "git_log",
		"shiftwork_task_status", "shiftwork_spill_read"
	);

	private static final Set<String> WORKSPACE_EDIT_TOOLS = Set.of(
		"write", "write_file", "edit", "edit_file", "replace_file_content", "multi_replace_file_content",
		"apply_patch", "patch", "delete_file", "create_file", "mkdir", "shiftwork_publish_artifact"
	);

	private static final Set<String> SENSITIVE_TOOLS = Set.of(
		"bash", "shell", "exec", "run_command", "terminal", "command", "process",
		"http", "fetch", "curl", "wget", "web_fetch", "network",
		"git_push", "gmail_search_recent", "shiftwork_create_subtask", "shiftwork_request_approval"
	);

	private AcpPermissionPolicy() {}

	public static PermissionEvaluation evaluate(
		Path worktreeRoot,
		String rawToolName,
		String rawKind,
		JsonNode params,
		Collection<ToolPermission> allowedTools
	) {
		return evaluate(worktreeRoot, rawToolName, rawKind, params, allowedTools, true);
	}

	public static PermissionEvaluation evaluate(
		Path worktreeRoot,
		String rawToolName,
		String rawKind,
		JsonNode params,
		Collection<ToolPermission> allowedTools,
		boolean allowWorkspaceWrite
	) {
		String toolName = normalize(rawToolName);
		String kind = normalize(rawKind);
		List<String> extractedPaths = extractCandidatePaths(params);

		if (worktreeRoot != null && !extractedPaths.isEmpty()) {
			Path normalizedRoot = worktreeRoot.toAbsolutePath().normalize();
			Path realRoot = realOrNormalized(normalizedRoot);
			for (String rawPath : extractedPaths) {
				if (escapesWorktree(normalizedRoot, realRoot, rawPath)) {
					return new PermissionEvaluation(
						Decision.DENY_OUT_OF_WORKTREE,
						rawToolName == null ? "tool" : rawToolName,
						categoryFor(toolName, kind),
						"Path escapes assigned run worktree: " + rawPath,
						extractedPaths
					);
				}
			}
		}

		if (isProtectedPath(extractedPaths)) {
			return new PermissionEvaluation(
				Decision.ESCALATE_APPROVAL,
				rawToolName == null ? "tool" : rawToolName,
				"protected_path",
				"Accessing protected configuration or git internals requires approval",
				extractedPaths
			);
		}

		if (SAFE_READ_TOOLS.contains(toolName) || "read".equals(kind)) {
			if (worktreeRoot != null && extractedPaths.isEmpty()) {
				return new PermissionEvaluation(
					Decision.ESCALATE_APPROVAL,
					rawToolName == null ? "read" : rawToolName,
					"read",
					"Read tool omitted verifiable worktree path",
					extractedPaths
				);
			}
			return new PermissionEvaluation(
				Decision.AUTO_ALLOW,
				rawToolName == null ? "read" : rawToolName,
				"read",
				"Read-only inspection inside worktree",
				extractedPaths
			);
		}

		boolean canWriteWorkspace = allowWorkspaceWrite
			&& allowedTools != null && allowedTools.contains(ToolPermission.LOCAL_WORKSPACE_WRITE);
		if ((WORKSPACE_EDIT_TOOLS.contains(toolName) || "edit".equals(kind)) && canWriteWorkspace && worktreeRoot != null) {
			if (extractedPaths.isEmpty()) {
				return new PermissionEvaluation(
					Decision.ESCALATE_APPROVAL,
					rawToolName == null ? "edit" : rawToolName,
					"edit",
					"Edit tool omitted verifiable worktree path",
					extractedPaths
				);
			}
			return new PermissionEvaluation(
				Decision.AUTO_ALLOW,
				rawToolName == null ? "edit" : rawToolName,
				"edit",
				"Workspace edit inside assigned worktree",
				extractedPaths
			);
		}

		if (SENSITIVE_TOOLS.contains(toolName) || "execute".equals(kind) || "bash".equals(kind) || "fetch".equals(kind)) {
			return new PermissionEvaluation(
				Decision.ESCALATE_APPROVAL,
				rawToolName == null ? kind : rawToolName,
				categoryFor(toolName, kind),
				"Sensitive tool execution requires human approval",
				extractedPaths
			);
		}

		return new PermissionEvaluation(
			Decision.ESCALATE_APPROVAL,
			rawToolName == null ? "tool" : rawToolName,
			categoryFor(toolName, kind),
			"Unclassified permission request escalated for approval",
			extractedPaths
		);
	}

	public static String selectOptionId(JsonNode optionsNode, boolean allow) {
		if (optionsNode == null || !optionsNode.isArray() || optionsNode.isEmpty()) {
			return allow ? "allow-once" : "reject-once";
		}
		String preferredKind = allow ? "allow_once" : "reject_once";
		String fallbackKind = allow ? "allow_always" : "reject_always";
		for (var option : optionsNode) {
			if (preferredKind.equals(option.path("kind").asString(""))) {
				String id = option.path("optionId").asString("");
				if (!id.isBlank()) return id;
			}
		}
		for (var option : optionsNode) {
			if (fallbackKind.equals(option.path("kind").asString(""))) {
				String id = option.path("optionId").asString("");
				if (!id.isBlank()) return id;
			}
		}
		for (var option : optionsNode) {
			String optKind = option.path("kind").asString("");
			boolean isAllowOption = optKind.startsWith("allow");
			if (isAllowOption == allow) {
				String id = option.path("optionId").asString("");
				if (!id.isBlank()) return id;
			}
		}
		return allow ? "allow-once" : "reject-once";
	}

	static boolean escapesWorktree(Path normalizedRoot, Path realRoot, String rawPath) {
		if (rawPath == null || rawPath.isBlank()) {
			return false;
		}
		String trimmed = normalizeUriOrPath(rawPath.strip());
		if (trimmed == null || trimmed.indexOf('\0') >= 0) {
			return true;
		}
		Path candidate = Path.of(trimmed);
		Path resolved = candidate.isAbsolute() ? candidate.normalize() : normalizedRoot.resolve(candidate).normalize();
		if (!resolved.startsWith(normalizedRoot)) {
			return true;
		}
		Path resolvedReal = realOrNormalized(resolved);
		return !resolvedReal.startsWith(realRoot);
	}

	private static String normalizeUriOrPath(String raw) {
		if (raw.startsWith("file://") || raw.startsWith("FILE://")) {
			try {
				URI uri = URI.create(raw);
				return uri.getPath();
			} catch (IllegalArgumentException ex) {
				return null;
			}
		}
		return raw;
	}

	private static Path realOrNormalized(Path path) {
		try {
			if (Files.exists(path)) {
				return path.toRealPath();
			}
			Path parent = path.getParent();
			while (parent != null && !Files.exists(parent)) {
				parent = parent.getParent();
			}
			if (parent != null) {
				Path realParent = parent.toRealPath();
				Path suffix = parent.relativize(path);
				return realParent.resolve(suffix).normalize();
			}
		} catch (IOException ignored) {
			return path.toAbsolutePath().normalize();
		}
		return path.toAbsolutePath().normalize();
	}

	private static boolean isProtectedPath(List<String> paths) {
		for (String raw : paths) {
			String decoded = normalizeUriOrPath(raw == null ? "" : raw.strip());
			if (decoded == null) return true;
			String lower = decoded.toLowerCase(Locale.ROOT).replace('\\', '/');
			if (lower.equals(".git") || lower.startsWith(".git/") || lower.contains("/.git/") || lower.endsWith("/.git")
				|| lower.endsWith("/.env") || lower.equals(".env") || lower.contains("/.env.") || lower.startsWith(".env.")) {
				return true;
			}
		}
		return false;
	}

	private static List<String> extractCandidatePaths(JsonNode params) {
		if (params == null || params.isNull()) {
			return List.of();
		}
		var out = new ArrayList<String>();
		collectPathFields(params, out, 0);
		return List.copyOf(out);
	}

	private static void collectPathFields(JsonNode node, List<String> out, int depth) {
		if (node == null || depth > 5) return;
		if (node.isObject()) {
			for (var entry : node.properties()) {
				String key = entry.getKey().toLowerCase(Locale.ROOT);
				JsonNode value = entry.getValue();
				if ((key.equals("path") || key.equals("filepath") || key.equals("file_path")
					|| key.equals("file") || key.equals("filename") || key.equals("dir") || key.equals("directory")
					|| key.equals("source") || key.equals("destination") || key.equals("uri") || key.equals("url")
					|| key.equals("cwd") || key.equals("target") || key.equals("targetpath") || key.equals("root"))
					&& value.isString()) {
					out.add(value.asString());
				} else if (key.equals("paths") && value.isArray()) {
					for (var item : value) {
						if (item.isString()) out.add(item.asString());
					}
				} else if (value.isObject() || value.isArray()) {
					collectPathFields(value, out, depth + 1);
				}
			}
		} else if (node.isArray()) {
			for (var item : node) {
				collectPathFields(item, out, depth + 1);
			}
		}
	}

	private static String normalize(String raw) {
		return raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
	}

	private static String categoryFor(String toolName, String kind) {
		if ("execute".equals(kind) || "bash".equals(toolName) || "shell".equals(toolName) || "run_command".equals(toolName)) {
			return "execute";
		}
		if ("edit".equals(kind) || WORKSPACE_EDIT_TOOLS.contains(toolName)) {
			return "edit";
		}
		if ("read".equals(kind) || SAFE_READ_TOOLS.contains(toolName)) {
			return "read";
		}
		return kind.isBlank() ? "tool" : kind;
	}
}
