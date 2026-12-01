package com.shiftwork.domain;

public enum RunStatus {
	QUEUED,
	QUEUED_NO_CONNECTION,
	AWAITING_LOCAL_RUNNER,
	AWAITING_MANUAL,
	RUNNING,
	AWAITING_APPROVAL,
	SUCCEEDED,
	FAILED,
	CANCELLED,
	TIMED_OUT;

	public boolean isTerminal() {
		return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == TIMED_OUT;
	}

	public boolean isActive() {
		return !isTerminal();
	}
}
