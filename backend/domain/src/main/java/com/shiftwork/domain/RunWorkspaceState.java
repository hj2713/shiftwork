package com.shiftwork.domain;

public enum RunWorkspaceState {
	PENDING,
	WAITING_SLOT,
	PROVISIONING,
	READY,
	COMPLETED_UNMERGED,
	MERGED,
	PRUNED,
	FAILED
}
