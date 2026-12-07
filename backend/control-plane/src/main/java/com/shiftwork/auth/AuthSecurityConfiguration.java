package com.shiftwork.auth;

import com.shiftwork.auth.human.HumanIdentityProvider;
import com.shiftwork.auth.human.SupabaseJwtIdentityProvider;
import jakarta.servlet.DispatcherType;
import java.net.URI;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Stateless OAuth2 JWT security configuration for human users, delegating claim verification
 * to {@link HumanIdentityProvider}.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class AuthSecurityConfiguration {

	private static final String COMPANIES_PATH = "/api/companies";
	private static final String HUMAN_AUTHORITY = "ROLE_SHIFTWORK_USER";

	private final HumanIdentityProvider identityProvider;

	public AuthSecurityConfiguration(ObjectProvider<HumanIdentityProvider> provider) {
		this.identityProvider = provider.getIfAvailable(SupabaseJwtIdentityProvider::new);
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		return http
			.csrf(AbstractHttpConfigurer::disable)
			.cors(Customizer.withDefaults())
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.authorizeHttpRequests(auth -> auth
				.dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
				.requestMatchers(HttpMethod.GET, "/api/health", "/actuator/health", "/actuator/info").permitAll()
				.requestMatchers(HttpMethod.GET, "/api/preview/runs/**").permitAll()
				.requestMatchers(HttpMethod.POST, "/api/webhooks/github").permitAll()
				.requestMatchers(HttpMethod.GET, "/api/oauth/openai-siwc/callback", "/api/oauth/google-gmail/callback").permitAll()
				.requestMatchers(HttpMethod.GET, "/api/oauth/openai-siwc/authorize", "/api/oauth/google-gmail/authorize").hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.GET, "/api/me").hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.PUT, "/api/me/profile").hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.GET, COMPANIES_PATH, COMPANIES_PATH + "/{companyId}").hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.POST, COMPANIES_PATH).hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers(HttpMethod.PATCH, COMPANIES_PATH + "/{companyId}").hasAuthority(HUMAN_AUTHORITY)
				.requestMatchers("/api/companies/**", "/api/me/connections/**", "/api/connections/**",
					"/api/agents/**", "/api/runs/**", "/api/runners/**", "/api/approvals/**",
					"/api/invitations/**").hasAuthority(HUMAN_AUTHORITY)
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
				HttpMethod.GET.name(), HttpMethod.POST.name(), HttpMethod.PUT.name(), HttpMethod.PATCH.name(),
				HttpMethod.DELETE.name(), HttpMethod.OPTIONS.name()));
			config.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, "Last-Event-ID"));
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
		AuthenticatedUser user = identityProvider.authenticate(jwt);
		return new PreAuthenticatedAuthenticationToken(user, null,
			List.of(new SimpleGrantedAuthority(HUMAN_AUTHORITY)));
	}
}
