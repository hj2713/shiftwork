package com.shiftwork.domain;

import com.shiftwork.common.security.CryptoUtils;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Computes deterministic SHA-256 contract hashes for canonical task requirement fields
 * (plus any schema custom fields flagged as {@code contractRelevant}).
 */
public final class TaskContractHash {

	private TaskContractHash() {}

	public static String compute(String title, String description, String acceptanceCriteria, List<UUID> linkedDocIds) {
		String cleanTitle = title == null ? "" : title.strip();
		String docs = (linkedDocIds == null || linkedDocIds.isEmpty())
			? ""
			: linkedDocIds.stream().map(UUID::toString).collect(Collectors.joining(","));
		String canonical = encodeNonNull(cleanTitle)
			+ "|" + encodeNullable(description)
			+ "|" + encodeNullable(acceptanceCriteria)
			+ "|" + encodeNonNull(docs);
		return CryptoUtils.sha256Hex(canonical);
	}

	public static String compute(String title, String description, String acceptanceCriteria,
		List<UUID> linkedDocIds, Map<String, Object> contractCustomFields) {
		if (contractCustomFields == null || contractCustomFields.isEmpty()) {
			return compute(title, description, acceptanceCriteria, linkedDocIds);
		}
		TreeMap<String, String> sorted = new TreeMap<>();
		for (var entry : contractCustomFields.entrySet()) {
			if (entry.getKey() != null && entry.getValue() != null) {
				String serialized = serializeValue(entry.getValue());
				if (!serialized.isEmpty()) {
					sorted.put(entry.getKey(), serialized);
				}
			}
		}
		if (sorted.isEmpty()) {
			return compute(title, description, acceptanceCriteria, linkedDocIds);
		}
		String cleanTitle = title == null ? "" : title.strip();
		String docs = (linkedDocIds == null || linkedDocIds.isEmpty())
			? ""
			: linkedDocIds.stream().map(UUID::toString).collect(Collectors.joining(","));
		String customSection = sorted.entrySet().stream()
			.map(e -> encodeNonNull(e.getKey()) + "=" + encodeNonNull(e.getValue()))
			.collect(Collectors.joining("&"));
		String canonical = encodeNonNull(cleanTitle)
			+ "|" + encodeNullable(description)
			+ "|" + encodeNullable(acceptanceCriteria)
			+ "|" + encodeNonNull(docs)
			+ "|" + encodeNonNull(customSection);
		return CryptoUtils.sha256Hex(canonical);
	}

	public static Map<String, Object> filterContractRelevant(Map<String, Object> all, Collection<String> contractRelevantKeys) {
		if (all == null || all.isEmpty() || contractRelevantKeys == null || contractRelevantKeys.isEmpty()) {
			return Map.of();
		}
		TreeMap<String, Object> filtered = new TreeMap<>();
		for (String key : contractRelevantKeys) {
			if (key != null && all.containsKey(key) && all.get(key) != null) {
				filtered.put(key, all.get(key));
			}
		}
		return filtered;
	}

	private static String serializeValue(Object value) {
		if (value == null) return "";
		if (value instanceof Collection<?> col) {
			return col.stream()
				.map(String::valueOf)
				.collect(Collectors.joining(",", "[", "]"));
		}
		return String.valueOf(value);
	}

	private static String encodeNonNull(String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		return bytes.length + ":" + value;
	}

	private static String encodeNullable(String value) {
		return value == null ? "-1" : encodeNonNull(value);
	}
}
