package com.shiftwork.auth;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.company.OwnerOnlyCompanyAuthorizer;
import com.shiftwork.auth.human.SupabaseJwtIdentityProvider;
import com.shiftwork.database.repository.CompanyRepository;
import com.shiftwork.database.repository.UserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

import static org.junit.jupiter.api.Assertions.*;

class AuthPoliciesTest {

	@Test
	void supabaseIdentityProviderEnforcesClaimsAndExtractsUser() {
		var provider = new SupabaseJwtIdentityProvider();
		Instant now = Instant.now();
		UUID subject = UUID.randomUUID();
		Jwt valid = Jwt.withTokenValue("tok")
			.header("alg", "ES256")
			.issuer("https://issuer.test/auth/v1")
			.subject(subject.toString())
			.issuedAt(now)
			.expiresAt(now.plusSeconds(300))
			.claim("role", "authenticated")
			.claim("is_anonymous", false)
			.claim("email", "alice@example.test")
			.claim("session_id", UUID.randomUUID().toString())
			.build();

		AuthenticatedUser user = provider.authenticate(valid);
		assertEquals(subject, user.subject());
		assertEquals("alice@example.test", user.email());

		Jwt anon = Jwt.withTokenValue("anon")
			.header("alg", "ES256")
			.issuer("https://issuer.test/auth/v1")
			.subject(subject.toString())
			.issuedAt(now)
			.expiresAt(now.plusSeconds(300))
			.claim("role", "authenticated")
			.claim("is_anonymous", true)
			.claim("email", "anon@example.test")
			.claim("session_id", UUID.randomUUID().toString())
			.build();
		assertThrows(InvalidBearerTokenException.class, () -> provider.authenticate(anon));
	}

	@Test
	void ownerOnlyAuthorizerEnforcesCompanyOwnershipWithoutDatabase() {
		UUID ownerId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		AuthenticatedUser caller = new AuthenticatedUser("https://issuer.test", UUID.randomUUID(), "alice@test", "Alice", Instant.now());

		UserRepository fakeUsers = new UserRepository() {
			@Override public Optional<UUID> findUserId(String issuer, UUID subject) { return Optional.of(ownerId); }
			@Override public UUID ensureUser(Identity identity) { return ownerId; }
			@Override public Profile loadAndRecordActivity(Identity identity, LocalDate day) { return null; }
			@Override public Profile saveOnboarding(UUID userId, String displayName, ProjectType projectType, WorkStyle workStyle) { return null; }
		};
		CompanyRepository fakeCompanies = new CompanyRepository() {
			@Override public Company createOwnedCompany(UUID oid, String name, String goal) { return null; }
			@Override public List<Company> listOwnedBy(UUID oid) { return List.of(); }
			@Override public Optional<Company> findOwnedBy(UUID cid, UUID oid) {
				return cid.equals(companyId) && oid.equals(ownerId)
					? Optional.of(new Company(cid, "Acme", null, Instant.now())) : Optional.empty();
			}
			@Override public Optional<Company> updateOwnedBy(UUID cid, UUID oid, String name, String goal) { return Optional.empty(); }
			@Override public Optional<Workspace> openOwnedBy(UUID cid, UUID oid) { return Optional.empty(); }
		};

		var authorizer = new OwnerOnlyCompanyAuthorizer(new CurrentUserService(fakeUsers), fakeCompanies);
		assertEquals(ownerId, authorizer.requireCompanyAccess(caller, companyId));
		assertThrows(ApiException.class, () -> authorizer.requireCompanyAccess(caller, UUID.randomUUID()));
	}
}
