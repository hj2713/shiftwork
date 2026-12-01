package com.shiftwork.auth;

import java.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public record AuthenticatedUser(String issuer, UUID subject, String email, String displayName, Instant issuedAt)
	implements Principal {

	public static AuthenticatedUser fromJwt(Jwt jwt, UUID subject, String email) {
		return new AuthenticatedUser(jwt.getIssuer().toString(), subject, email, displayName(jwt), jwt.getIssuedAt());
	}

	@Override
	public String getName() {
		return subject.toString();
	}

	private static String displayName(Jwt jwt) {
		if (jwt.getClaims().get("user_metadata") instanceof Map<?, ?> metadata) {
			for (String key : new String[] {"display_name", "full_name", "name"}) {
				if (metadata.get(key) instanceof String value) {
					String name = value.strip();
					if (!name.isBlank() && name.length() <= 120 && name.indexOf(0) < 0) {
						return name;
					}
				}
			}
		}
		return null;
	}
}
