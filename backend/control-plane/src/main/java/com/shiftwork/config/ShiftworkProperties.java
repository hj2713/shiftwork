package com.shiftwork.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Top-level Shiftwork configuration properties.
 */
@ConfigurationProperties(prefix = "shiftwork")
public record ShiftworkProperties(String storageDir) {

	/**
	 * Resolves the configured storage directory, defaulting to {@code ~/.shiftwork/storage}
	 * outside the application repository.
	 */
	public static Path resolveStorageRoot(ShiftworkProperties properties) {
		String configured = properties == null || properties.storageDir() == null || properties.storageDir().isBlank()
			? Path.of(System.getProperty("user.home"), ".shiftwork", "storage").toString()
			: properties.storageDir().strip();
		return Path.of(configured).toAbsolutePath().normalize();
	}
}
