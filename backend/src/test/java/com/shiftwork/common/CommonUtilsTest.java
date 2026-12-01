package com.shiftwork.common;

import com.shiftwork.common.security.CryptoUtils;
import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.common.util.HttpUtils;
import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.common.util.TimeUtils;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CommonUtilsTest {

	@Test
	void nullSafeAndCollectionHelpersPreventNullPointerAndDuplicates() {
		assertEquals(List.of(), NullSafe.orEmpty((List<String>) null));
		assertEquals(Map.of(), NullSafe.orEmpty((Map<String, String>) null));
		assertEquals("", NullSafe.orEmpty((String) null));
		assertEquals("fallback", NullSafe.orDefault(null, "fallback"));
		assertEquals(5, NullSafe.mapOrDefault("hello", String::length, 0));
		assertEquals(0, NullSafe.mapOrDefault((String) null, String::length, 0));
		assertThrows(IllegalArgumentException.class, () -> NullSafe.requireNonNull(null, "agentId"));

		List<String> withNullsAndDupes = Arrays.asList("a", null, "b", "a", "c");
		assertEquals(List.of("a", "b", "c"), CollectionUtils.deduplicatePreserveOrder(withNullsAndDupes));
		assertEquals(List.of("b", "a", "c"), CollectionUtils.tail(List.of("x", "y", "b", "a", "c"), 3));
		assertTrue(CollectionUtils.hasDuplicates(List.of("a", "b", "a")));
		assertFalse(CollectionUtils.hasDuplicates(List.of("a", "b", "c")));
		assertEquals(List.of("lead", "a", "b"), CollectionUtils.prependIfMissing("lead", List.of("a", "b", "a")));
	}

	@Test
	void textTimeHttpAndCryptoUtilsHandleEdgeCasesCleanly() {
		assertNull(TextUtils.stripToNull("   "));
		assertEquals("abc", TextUtils.stripToNull("  abc  "));
		assertEquals("hello-world-2", TextUtils.slugify("Hello, World! 2"));
		assertEquals("abc...", TextUtils.truncateWithEllipsis("abcdefghi", 6));
		assertEquals("A\n\nB", TextUtils.joinNonBlank("\n\n", " A ", null, "   ", "B"));
		assertTrue(TextUtils.hasNullByte("bad\0text"));

		assertEquals(300, TimeUtils.clampTimeoutSeconds(-5, 300, 3600));
		assertEquals(3600, TimeUtils.clampTimeoutSeconds(9999, 300, 3600));
		assertEquals(45L, TimeUtils.parseRetryAfterOrNull(" 45 ", 600L));
		assertNull(TimeUtils.parseRetryAfterOrNull("not-a-number", 600L));
		Instant fallback = Instant.parse("2026-01-01T00:00:00Z");
		assertEquals(fallback, TimeUtils.parseInstantOrDefault("bad", fallback));

		assertEquals("https://app.shiftwork.test",
			HttpUtils.sanitizeReturnOrigin("https://evil.test", "https://app.shiftwork.test"));
		assertEquals("http://localhost:5173",
			HttpUtils.sanitizeReturnOrigin("http://localhost:5173", ""));

		String verifier = CryptoUtils.randomUrlToken(32);
		assertEquals(64, CryptoUtils.sha256Hex("state-1").length());
		assertFalse(CryptoUtils.pkceS256Challenge(verifier).contains("="));
		assertTrue(CryptoUtils.constantTimeEquals("abc", "abc"));
		assertFalse(CryptoUtils.constantTimeEquals("abc", "abd"));
	}
}
