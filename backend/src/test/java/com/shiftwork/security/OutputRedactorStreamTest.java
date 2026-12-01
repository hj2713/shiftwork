package com.shiftwork.security;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutputRedactorStreamTest {

	@Test
	void scrubsSecretsSplitAcrossArbitraryWordAndTokenChunks() {
		OutputRedactor redactor = new OutputRedactor();

		List<String> cases = List.of(
			"sk-proj-1234567890abcdef1234",
			"swr_1234567890abcdef1234",
			"swp_1234567890abcdef1234",
			"oaiapp_1234567890abcdef1234",
			"AIzaSyDummyGoogleKey123456789012345",
			"Bearer super_secret_token_value",
			"Authorization: Bearer another-secret-token",
			"x-api-key: secret-api-key-value"
		);

		for (String secret : cases) {
			String fullInput = "Prefix text " + secret + " suffix text\n";
			for (int split = 1; split < secret.length(); split++) {
				var stream = redactor.newStreamRedactor();
				StringBuilder out = new StringBuilder();
				out.append(stream.process("Prefix text " + secret.substring(0, split)));
				assertFalse(out.toString().contains(secret.substring(0, Math.min(4, secret.length()))),
					"Leaked prefix for secret " + secret + " at split " + split + ": " + out);
				out.append(stream.process(secret.substring(split) + " suffix text\n"));
				out.append(stream.flush());
				assertEquals("Prefix text [REDACTED_SECRET] suffix text\n", out.toString());
			}

			// Character-by-character streaming must never leak a partial secret either
			var charStream = redactor.newStreamRedactor();
			StringBuilder charOut = new StringBuilder();
			for (int i = 0; i < fullInput.length(); i++) {
				charOut.append(charStream.process(fullInput.substring(i, i + 1)));
				assertFalse(charOut.toString().contains("1234567890"), "Leaked middle characters: " + charOut);
				assertFalse(charOut.toString().contains("super_secret"), "Leaked bearer characters: " + charOut);
				assertFalse(charOut.toString().contains("another-secret"), "Leaked auth characters: " + charOut);
				assertFalse(charOut.toString().contains("secret-api-key"), "Leaked api key characters: " + charOut);
			}
			charOut.append(charStream.flush());
			assertEquals("Prefix text [REDACTED_SECRET] suffix text\n", charOut.toString());
		}
	}

	@Test
	void flushesNormalTextWithoutWaitingForNewlineAndHandlesTrailingSecretAtEof() {
		OutputRedactor redactor = new OutputRedactor();
		var stream = redactor.newStreamRedactor();

		String first = stream.process("Hello world ");
		assertEquals("Hello world ", first);

		String held = stream.process("sk-1234567890abcdef1234");
		assertEquals("", held);

		String flushed = stream.flush();
		assertEquals("[REDACTED_SECRET]", flushed);
	}

	@Test
	void boundsHoldbackOnVeryLongUnbrokenSecretAndDoesNotLeakRemainder() {
		OutputRedactor redactor = new OutputRedactor();
		var stream = redactor.newStreamRedactor();

		String longSecret = "sk-" + "A".repeat(6000);
		StringBuilder out = new StringBuilder();
		out.append(stream.process("Header "));
		out.append(stream.process(longSecret));
		out.append(stream.process(" tail"));
		out.append(stream.flush());

		assertFalse(out.toString().contains("AAAA"), "Leaked overflow secret body: " + out);
		assertEquals("Header [REDACTED_SECRET] tail", out.toString());
	}
}
