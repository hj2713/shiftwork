package com.shiftwork.company;

import java.time.Instant;
import java.util.UUID;

record CompanyProfile(UUID id, String name, String goal, Instant createdAt,
	Instant emergencyPausedAt, String emergencyPausedReason) {

	CompanyProfile(UUID id, String name, String goal, Instant createdAt) {
		this(id, name, goal, createdAt, null, null);
	}
}
