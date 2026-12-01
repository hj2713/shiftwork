package com.shiftwork.auth.human;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

/**
 * Default {@link HumanIdentityProvider} verifying Supabase-issued JWT claims.
 */
@Component
public class SupabaseJwtIdentityProvider implements HumanIdentityProvider {

	@Override
	public AuthenticatedUser authenticate(Jwt jwt) {
		if (jwt == null) {
			throw new InvalidBearerTokenException("A signed-in Shiftwork user is required");
		}
		Object emailClaim = jwt.getClaims().get("email");
		if (!"authenticated".equals(jwt.getClaims().get("role"))
			|| !Boolean.FALSE.equals(jwt.getClaims().get("is_anonymous"))
			|| !(emailClaim instanceof String email)
			|| email.isBlank()
			|| email.length() > 254
			|| TextUtils.hasNullByte(email)
			|| jwt.getIssuer() == null
			|| jwt.getIssuedAt() == null
			|| jwt.getExpiresAt() == null) {
			throw new InvalidBearerTokenException("A signed-in Shiftwork user is required");
		}

		UUID subject;
		try {
			subject = UUID.fromString(jwt.getSubject());
			UUID.fromString(jwt.getClaimAsString("session_id"));
		} catch (IllegalArgumentException | NullPointerException ex) {
			throw new InvalidBearerTokenException("A user and session identifier are required");
		}

		return AuthenticatedUser.fromJwt(jwt, subject, email);
	}
}
