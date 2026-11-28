package com.shiftwork.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkspaceRefTest {

	@Test
	void rejectsBlankWorkspaceId() {
		assertThrows(IllegalArgumentException.class, () -> new WorkspaceRef(" ", "/tmp/ws", "main"));
	}

	@Test
	void preservesWorkspaceFields() {
		var ref = new WorkspaceRef("ws-1", "/tmp/ws-1", "task-1");
		assertEquals("ws-1", ref.workspaceId());
		assertEquals("/tmp/ws-1", ref.rootPath());
		assertEquals("task-1", ref.branchName());
	}

}
