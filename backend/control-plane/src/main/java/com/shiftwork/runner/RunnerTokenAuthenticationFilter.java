package com.shiftwork.runner;

import com.shiftwork.auth.runner.RunnerAuthenticator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

final class RunnerTokenAuthenticationFilter extends OncePerRequestFilter {
	private final RunnerAuthenticator runners;

	RunnerTokenAuthenticationFilter(RunnerAuthenticator runners) {
		this.runners = runners;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
		throws ServletException, IOException {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
			var principal = runners.authenticate(header.substring(7));
			if (principal.isEmpty()) {
				response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
				return;
			}
			var context = SecurityContextHolder.createEmptyContext();
			context.setAuthentication(new PreAuthenticatedAuthenticationToken(principal.get(), null,
				List.of(new SimpleGrantedAuthority("ROLE_SHIFTWORK_RUNNER"))));
			SecurityContextHolder.setContext(context);
		}
		chain.doFilter(request, response);
	}
}
