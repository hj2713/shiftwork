package com.shiftwork.runner;

import com.shiftwork.common.security.CryptoUtils;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Component;

@Component
public final class RunnerTokenService {
	private final SecureRandom random = new SecureRandom();

	String generate(String prefix) {
		byte[] entropy = new byte[32];
		random.nextBytes(entropy);
		return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
	}

	String hash(String token) {
		return CryptoUtils.sha256Hex(token);
	}
}
