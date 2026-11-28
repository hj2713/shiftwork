package com.shiftwork.domain;

/**
 * Reference to an isolated execution workspace assigned to a task or run.
 */
public record WorkspaceRef(String workspaceId, String rootPath, String branchName) {

	public WorkspaceRef {
		if (workspaceId == null || workspaceId.isBlank()) {
			throw new IllegalArgumentException("workspaceId must not be blank");
		}
		if (rootPath == null || rootPath.isBlank()) {
			throw new IllegalArgumentException("rootPath must not be blank");
		}
	}

}
