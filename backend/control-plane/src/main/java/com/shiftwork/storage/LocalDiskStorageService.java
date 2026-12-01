package com.shiftwork.storage;

import com.shiftwork.config.ShiftworkProperties;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class LocalDiskStorageService implements StorageService {
	private final Path root;

	public LocalDiskStorageService(ShiftworkProperties properties) {
		String configured = properties == null || properties.storageDir() == null || properties.storageDir().isBlank()
			? "./data/storage"
			: properties.storageDir().strip();
		this.root = Path.of(configured).toAbsolutePath().normalize();
	}

	@Override
	public void put(String key, InputStream content) {
		Path target = resolveSafePath(key);
		try {
			Files.createDirectories(target.getParent());
			Path temp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
			try {
				Files.copy(content, temp, StandardCopyOption.REPLACE_EXISTING);
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException moveEx) {
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
			} finally {
				Files.deleteIfExists(temp);
			}
		} catch (IOException ex) {
			throw new UncheckedIOException("Failed to write storage object: " + key, ex);
		}
	}

	@Override
	public Optional<InputStream> get(String key) {
		Path target = resolveSafePath(key);
		if (!Files.isRegularFile(target)) {
			return Optional.empty();
		}
		try {
			return Optional.of(Files.newInputStream(target));
		} catch (IOException ex) {
			throw new UncheckedIOException("Failed to read storage object: " + key, ex);
		}
	}

	@Override
	public boolean exists(String key) {
		return Files.isRegularFile(resolveSafePath(key));
	}

	private static final int MAX_LINE_CHARS = 16_384;
	private static final int MAX_PAGE_TEXT_BYTES = 262_144;

	@Override
	public Optional<LineSlice> readLineRange(String key, int startLine, int limit, Pattern grepPattern) {
		Path target = resolveSafePath(key);
		if (!Files.isRegularFile(target)) {
			return Optional.empty();
		}
		int safeStart = Math.max(1, startLine);
		int safeLimit = Math.max(1, limit);
		List<String> collected = new ArrayList<>(Math.min(safeLimit, 256));
		int lineNumber = 0;
		long endLine = safeStart - 1L;
		boolean hasMore = false;
		int totalUtf8Bytes = 0;
		try (BufferedReader reader = Files.newBufferedReader(target, StandardCharsets.UTF_8)) {
			String line;
			while ((line = reader.readLine()) != null) {
				lineNumber++;
				if (lineNumber < safeStart) {
					continue;
				}
				boolean matched = grepPattern == null || grepPattern.matcher(line).find();
				if (!matched) {
					continue;
				}
				String entry = grepPattern == null ? line : "L" + lineNumber + ": " + line;
				if (entry.length() > MAX_LINE_CHARS) {
					entry = entry.substring(0, MAX_LINE_CHARS) + "... [line truncated; use byteOffset paging]";
				}
				int entryBytes = entry.getBytes(StandardCharsets.UTF_8).length + 1;
				if (collected.size() >= safeLimit || (!collected.isEmpty() && totalUtf8Bytes + entryBytes > MAX_PAGE_TEXT_BYTES)) {
					hasMore = true;
					break;
				}
				collected.add(entry);
				totalUtf8Bytes += entryBytes;
				endLine = lineNumber;
			}
			return Optional.of(new LineSlice(lineNumber, safeStart, endLine, hasMore, List.copyOf(collected)));
		} catch (IOException ex) {
			throw new UncheckedIOException("Failed to read storage lines: " + key, ex);
		}
	}

	@Override
	public Optional<ByteSlice> readByteRange(String key, long startByte, int maxBytes) {
		Path target = resolveSafePath(key);
		if (!Files.isRegularFile(target)) {
			return Optional.empty();
		}
		long safeStart = Math.max(0L, startByte);
		int safeMax = Math.max(1, maxBytes);
		try (SeekableByteChannel channel = Files.newByteChannel(target, StandardOpenOption.READ)) {
			long totalBytes = channel.size();
			if (safeStart >= totalBytes) {
				return Optional.of(new ByteSlice(totalBytes, safeStart, totalBytes, false, new byte[0]));
			}
			channel.position(safeStart);
			int toRead = (int) Math.min(safeMax, totalBytes - safeStart);
			ByteBuffer buf = ByteBuffer.allocate(toRead);
			while (buf.hasRemaining()) {
				if (channel.read(buf) < 0) {
					break;
				}
			}
			byte[] data = buf.array();
			int actualRead = buf.position();
			if (actualRead < data.length) {
				byte[] trimmed = new byte[actualRead];
				System.arraycopy(data, 0, trimmed, 0, actualRead);
				data = trimmed;
			}
			long endByte = safeStart + data.length;
			return Optional.of(new ByteSlice(totalBytes, safeStart, endByte, endByte < totalBytes, data));
		} catch (IOException ex) {
			throw new UncheckedIOException("Failed to read storage bytes: " + key, ex);
		}
	}

	private Path resolveSafePath(String key) {
		if (key == null || key.isBlank() || key.indexOf('\0') >= 0 || key.startsWith("/") || key.contains("\\")) {
			throw new IllegalArgumentException("Invalid storage key");
		}
		Path resolved = root.resolve(key).normalize();
		if (!resolved.startsWith(root) || resolved.equals(root)) {
			throw new IllegalArgumentException("Storage key escapes root directory");
		}
		return resolved;
	}
}
