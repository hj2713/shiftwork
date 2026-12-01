package com.shiftwork.runner;

import com.shiftwork.auth.runner.RunnerAuthenticator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@Configuration(proxyBeanMethods = false)
public class RunnerSecurityConfiguration {
	@Bean
	@Order(1)
	SecurityFilterChain runnerChain(HttpSecurity http, RunnerAuthenticator runners) throws Exception {
		return http.securityMatcher("/api/runner/**")
			.csrf(AbstractHttpConfigurer::disable)
			.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.addFilterBefore(new RunnerTokenAuthenticationFilter(runners), AnonymousAuthenticationFilter.class)
			.exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, ex) -> response.setStatus(401)))
			.authorizeHttpRequests(auth -> auth.requestMatchers(HttpMethod.POST, "/api/runner/pair").permitAll()
				.anyRequest().hasAuthority("ROLE_SHIFTWORK_RUNNER"))
			.build();
	}
}
