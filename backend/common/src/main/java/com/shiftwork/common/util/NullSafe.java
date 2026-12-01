package com.shiftwork.common.util;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Null-safety helpers used across all Shiftwork backend modules.
 */
public final class NullSafe {

	private NullSafe() {}

	public static <T> List<T> orEmpty(List<T> list) {
		return list == null ? List.of() : list;
	}

	public static <T> Set<T> orEmpty(Set<T> set) {
		return set == null ? Set.of() : set;
	}

	public static <K, V> Map<K, V> orEmpty(Map<K, V> map) {
		return map == null ? Map.of() : map;
	}

	public static String orEmpty(String value) {
		return value == null ? "" : value;
	}

	public static <T> T orDefault(T value, T fallback) {
		return value != null ? value : fallback;
	}

	public static <T> T orGet(T value, Supplier<T> fallback) {
		Objects.requireNonNull(fallback, "fallback");
		return value != null ? value : fallback.get();
	}

	public static <T, R> R mapOrDefault(T value, Function<T, R> mapper, R fallback) {
		Objects.requireNonNull(mapper, "mapper");
		if (value == null) return fallback;
		R mapped = mapper.apply(value);
		return mapped != null ? mapped : fallback;
	}

	public static <T> T requireNonNull(T value, String fieldName) {
		if (value == null) {
			throw new IllegalArgumentException(fieldName + " must not be null");
		}
		return value;
	}
}
