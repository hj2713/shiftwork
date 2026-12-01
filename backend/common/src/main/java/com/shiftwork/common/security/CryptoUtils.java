package com.shiftwork.common.security;

import com.shiftwork.common.util.NullSafe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Shared cryptographic hashing, PKCE, and random token utilities.
 */
public final class CryptoUtils {

	private static final SecureRandom RANDOM = new SecureRandom();

	private CryptoUtils() {}

	public static String randomUrlToken(int byteCount) {
		byte[] bytes = new byte[Math.max(16, byteCount)];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	public static String sha256Hex(String value) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
				.digest(NullSafe.orEmpty(value).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}

	public static String pkceS256Challenge(String verifier) {
		NullSafe.requireNonNull(verifier, "verifier");
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
				.digest(verifier.getBytes(StandardCharsets.US_ASCII));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}

	public static boolean constantTimeEquals(String expected, String actual) {
		if (expected == null || actual == null) return false;
		return MessageDigest.isEqual(
			expected.getBytes(StandardCharsets.UTF_8),
			actual.getBytes(StandardCharsets.UTF_8));
	}
}
