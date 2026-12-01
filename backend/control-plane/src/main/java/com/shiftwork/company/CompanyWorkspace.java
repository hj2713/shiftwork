package com.shiftwork.company;

import java.time.Instant;
import java.util.UUID;

/**
 * Private company workspace view returned when opening a company, pairing core profile fields
 * with counts of the company’s saved agents, tasks, and documents.
 */
record CompanyWorkspace(UUID id, String name, String goal, Instant createdAt, Summary summary,
	Instant emergencyPausedAt, String emergencyPausedReason) {

	CompanyWorkspace(UUID id, String name, String goal, Instant createdAt, Summary summary) {
		this(id, name, goal, createdAt, summary, null, null);
	}

	static CompanyWorkspace from(CompanyProfile company) {
		return new CompanyWorkspace(company.id(), company.name(), company.goal(), company.createdAt(),
			Summary.EMPTY, company.emergencyPausedAt(), company.emergencyPausedReason());
	}

	record Summary(int agentCount, int taskCount, int documentCount) {
		static final Summary EMPTY = new Summary(0, 0, 0);
	}

}
