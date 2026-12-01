package com.shiftwork.auth.human;

import com.shiftwork.auth.AuthenticatedUser;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Extensible contract for verifying human identity tokens (Supabase JWT today, OIDC/SSO providers later).
 */
public interface HumanIdentityProvider {

	AuthenticatedUser authenticate(Jwt jwt);
}
