package com.shiftwork.common.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Null-safe immutable collection helpers.
 */
public final class CollectionUtils {

	private CollectionUtils() {}

	public static boolean isEmpty(Collection<?> collection) {
		return collection == null || collection.isEmpty();
	}

	public static boolean isEmpty(Map<?, ?> map) {
		return map == null || map.isEmpty();
	}

	public static <T> List<T> safeCopy(List<T> items) {
		if (items == null || items.isEmpty()) return List.of();
		List<T> filtered = new ArrayList<>(items.size());
		for (T item : items) {
			if (item != null) filtered.add(item);
		}
		return filtered.isEmpty() ? List.of() : List.copyOf(filtered);
	}

	public static <K, V> Map<K, V> safeCopy(Map<K, V> map) {
		if (map == null || map.isEmpty()) return Map.of();
		Map<K, V> filtered = new LinkedHashMap<>();
		for (var entry : map.entrySet()) {
			if (entry.getKey() != null && entry.getValue() != null) {
				filtered.put(entry.getKey(), entry.getValue());
			}
		}
		return filtered.isEmpty() ? Map.of() : Map.copyOf(filtered);
	}

	public static <T> List<T> deduplicatePreserveOrder(Collection<T> items) {
		if (items == null || items.isEmpty()) return List.of();
		LinkedHashSet<T> unique = new LinkedHashSet<>();
		for (T item : items) {
			if (item != null) unique.add(item);
		}
		return unique.isEmpty() ? List.of() : List.copyOf(unique);
	}

	public static <T> boolean hasDuplicates(Collection<T> items) {
		if (items == null || items.size() <= 1) return false;
		HashSet<T> seen = new HashSet<>(items.size());
		for (T item : items) {
			if (!seen.add(item)) return true;
		}
		return false;
	}

	public static <T> List<T> tail(List<T> items, int maxItems) {
		if (items == null || items.isEmpty() || maxItems <= 0) return List.of();
		if (items.size() <= maxItems) return List.copyOf(items);
		return List.copyOf(items.subList(items.size() - maxItems, items.size()));
	}

	public static <T> List<T> prependIfMissing(T head, List<T> items) {
		Objects.requireNonNull(head, "head");
		List<T> deduped = deduplicatePreserveOrder(items);
		if (deduped.contains(head)) return deduped;
		List<T> out = new ArrayList<>(deduped.size() + 1);
		out.add(head);
		out.addAll(deduped);
		return List.copyOf(out);
	}
}
