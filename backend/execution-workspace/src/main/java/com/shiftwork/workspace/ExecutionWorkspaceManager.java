package com.shiftwork.workspace;

import com.shiftwork.domain.WorkspaceRef;

/**
 * Boundary for preparing and cleaning up isolated task/run workspaces.
 */
public interface ExecutionWorkspaceManager {

	WorkspaceRef prepare(String projectId, String taskId);

}
