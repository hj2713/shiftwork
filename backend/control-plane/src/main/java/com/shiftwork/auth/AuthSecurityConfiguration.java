package com.shiftwork.auth;

import jakarta.servlet.DispatcherType;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class AuthSecurityConfiguration {

	private static final String COMPANIES_PATH = "/api/companies";
	private static final String HUMAN_AUTHORITY = "ROLE_SHIFTWORK_USER";

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		return http
			// The API accepts bearer tokens through the Authorization header and uses no session cookies.
			.csrf(AbstractHttpConfigurer::disable)
			.cors(Customizer.withDefaults())
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.authorizeHttpRequests(auth -> auth
				.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
				.requestMatchers(HttpMethod.GET, "/api/health", "/actuator/health", "/actuator/info").permitAll()
				.requestMatchers(HttpMethod.GET, "/api/me").hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.PUT, "/api/me/profile").hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.GET, COMPANIES_PATH, COMPANIES_PATH + "/{companyId}").hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.POST, COMPANIES_PATH).hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.PATCH, COMPANIES_PATH + "/{companyId}").hasAuthority(HUMAN_AUTHORITY)
				.anyRequest().denyAll())
			.oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(this::authenticateHuman)))
			.build();
	}

	@Bean
	UrlBasedCorsConfigurationSource corsConfigurationSource(@Value("${shiftwork.web-origin:}") String webOrigin) {
		var source = new UrlBasedCorsConfigurationSource();
		if (!webOrigin.isBlank()) {
			var config = new CorsConfiguration();
			config.setAllowedOrigins(List.of(browserOrigin(webOrigin.strip())));
			config.setAllowedMethods(List.of(
				HttpMethod.GET.name(), HttpMethod.POST.name(), HttpMethod.PUT.name(), HttpMethod.PATCH.name()));
			config.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE));
			config.setExposedHeaders(List.of(HttpHeaders.LOCATION));
			source.registerCorsConfiguration("/api/**", config);
		}
		return source;
	}

	private static String browserOrigin(String value) {
		URI origin;
		try {
			origin = URI.create(value);
		} catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException("SHIFTWORK_WEB_ORIGIN must be a single HTTP(S) origin");
		}
		if (!("http".equals(origin.getScheme()) || "https".equals(origin.getScheme())) || origin.getHost() == null
			|| origin.getRawUserInfo() != null || origin.getRawQuery() != null || origin.getRawFragment() != null
			|| !(origin.getRawPath().isEmpty() || "/".equals(origin.getRawPath()))) {
			throw new IllegalArgumentException("SHIFTWORK_WEB_ORIGIN must be a single HTTP(S) origin");
		}
		return origin.getScheme() + "://" + origin.getRawAuthority();
	}

	private PreAuthenticatedAuthenticationToken authenticateHuman(Jwt jwt) {
		Object emailClaim = jwt.getClaims().get("email");
		if (!"authenticated".equals(jwt.getClaims().get("role"))
			|| !Boolean.FALSE.equals(jwt.getClaims().get("is_anonymous"))
			|| !(emailClaim instanceof String email) || email.isBlank() || email.length() > 254 || email.indexOf(0) >= 0
			|| jwt.getIssuer() == null || jwt.getIssuedAt() == null || jwt.getExpiresAt() == null) {
			throw new InvalidBearerTokenException("A signed-in Shiftwork user is required");
		}

		UUID subject;
		try {
			subject = UUID.fromString(jwt.getSubject());
			UUID.fromString(jwt.getClaimAsString("session_id"));
		} catch (IllegalArgumentException | NullPointerException ex) {
			throw new InvalidBearerTokenException("A user and session identifier are required");
		}

		return new PreAuthenticatedAuthenticationToken(AuthenticatedUser.fromJwt(jwt, subject, email), null,
			List.of(new SimpleGrantedAuthority(HUMAN_AUTHORITY)));
	}

}
