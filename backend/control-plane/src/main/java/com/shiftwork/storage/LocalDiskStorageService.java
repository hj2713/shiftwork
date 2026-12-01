package com.shiftwork.storage;

import com.shiftwork.config.ShiftworkProperties;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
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
