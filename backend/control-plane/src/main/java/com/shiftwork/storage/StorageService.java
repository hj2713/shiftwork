package com.shiftwork.storage;

import java.io.InputStream;
import java.util.Optional;

/**
 * Storage boundary for raw run logs and execution artifacts.
 */
public interface StorageService {

	void put(String key, InputStream content);

	Optional<InputStream> get(String key);

}
