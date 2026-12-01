package com.shiftwork.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@Configuration(proxyBeanMethods = false)
public class AgentToolSecurityConfiguration {

	@Bean
	@Order(2)
	SecurityFilterChain agentToolChain(HttpSecurity http, CapabilityTokenService capabilityTokens) throws Exception {
		return http.securityMatcher("/api/agent-tools/**", "/api/mcp/**")
			.csrf(AbstractHttpConfigurer::disable)
			.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.addFilterBefore(new AgentCapabilityTokenAuthenticationFilter(capabilityTokens), AnonymousAuthenticationFilter.class)
			.exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, ex) -> response.setStatus(401)))
			.authorizeHttpRequests(auth -> auth.anyRequest().hasAuthority("ROLE_SHIFTWORK_AGENT_TOOL"))
			.build();
	}
}
