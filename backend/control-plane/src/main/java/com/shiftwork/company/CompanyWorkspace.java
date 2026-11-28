package com.shiftwork.company;

import java.time.Instant;
import java.util.UUID;

/**
 * Private company workspace view returned when opening a company, pairing core profile fields
 * with overview summary counts until agent, task, and document tables are introduced.
 */
record CompanyWorkspace(UUID id, String name, String goal, Instant createdAt, Summary summary) {

	static CompanyWorkspace from(CompanyProfile company) {
		return new CompanyWorkspace(company.id(), company.name(), company.goal(), company.createdAt(), Summary.EMPTY);
	}

	record Summary(int agentCount, int taskCount, int documentCount) {
		static final Summary EMPTY = new Summary(0, 0, 0);
	}

}
