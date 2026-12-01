package com.shiftwork.domain;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.zone.ZoneRulesException;

/**
 * Pure domain validation and evaluation for agent working hours and timezones.
 */
public final class WorkingHoursPolicy {

	private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

	private WorkingHoursPolicy() {}

	public static void validate(String timezone, String shiftStartLocal, String shiftEndLocal) {
		if (timezone != null && !timezone.isBlank()) {
			try {
				ZoneId.of(timezone.strip());
			} catch (ZoneRulesException ex) {
				throw new IllegalArgumentException("Invalid timezone");
			}
		}
		boolean hasStart = shiftStartLocal != null && !shiftStartLocal.isBlank();
		boolean hasEnd = shiftEndLocal != null && !shiftEndLocal.isBlank();
		if (hasStart != hasEnd) {
			throw new IllegalArgumentException("Both shift start and shift end must be configured together");
		}
		if (hasStart) {
			parseTime(shiftStartLocal);
			parseTime(shiftEndLocal);
		}
	}

	public static boolean isWithinShift(AgentSettings.Heartbeat heartbeat, Instant instant) {
		if (heartbeat == null) return false;
		String startRaw = heartbeat.shiftStartLocal();
		String endRaw = heartbeat.shiftEndLocal();
		if (startRaw == null || startRaw.isBlank() || endRaw == null || endRaw.isBlank()) {
			return true;
		}
		ZoneId zone = heartbeat.timezone() == null || heartbeat.timezone().isBlank()
			? ZoneId.of("UTC")
			: ZoneId.of(heartbeat.timezone().strip());
		LocalTime start = parseTime(startRaw);
		LocalTime end = parseTime(endRaw);
		if (start.equals(end)) {
			return true;
		}
		LocalTime current = instant.atZone(zone).toLocalTime();
		if (start.isBefore(end)) {
			return !current.isBefore(start) && current.isBefore(end);
		}
		// Overnight shift (e.g. 22:00 -> 06:00)
		return !current.isBefore(start) || current.isBefore(end);
	}

	private static LocalTime parseTime(String raw) {
		String clean = raw == null ? "" : raw.strip();
		if (clean.length() != 5) {
			throw new IllegalArgumentException("Working hours must use HH:mm format");
		}
		try {
			return LocalTime.parse(clean, HH_MM);
		} catch (DateTimeParseException ex) {
			throw new IllegalArgumentException("Working hours must use HH:mm format", ex);
		}
	}
}
