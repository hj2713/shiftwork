package com.shiftwork.storage;

import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Storage boundary for raw run logs and execution artifacts.
 */
public interface StorageService {

	record LineSlice(int totalLines, long startLine, long endLine, boolean hasMore, List<String> lines) {}

	record ByteSlice(long totalBytes, long startByte, long endByte, boolean hasMore, byte[] bytes) {}

	void put(String key, InputStream content);

	Optional<InputStream> get(String key);

	boolean exists(String key);

	Optional<LineSlice> readLineRange(String key, int startLine, int limit, Pattern grepPattern);

	Optional<ByteSlice> readByteRange(String key, long startByte, int maxBytes);

}
