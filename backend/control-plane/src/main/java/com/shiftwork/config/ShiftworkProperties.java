package com.shiftwork.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Top-level Shiftwork configuration properties.
 */
@ConfigurationProperties(prefix = "shiftwork")
public record ShiftworkProperties(String storageDir) {
}
