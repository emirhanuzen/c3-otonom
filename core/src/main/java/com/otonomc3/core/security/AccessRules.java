package com.otonomc3.core.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.otonomc3.core.config.SimProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;

/**
 * Which role a request needs: the one table the filter chain decides with and the 403 answer explains from. The
 * first matching rule counts. What no rule names needs IZLEYICI to read and YONETICI to write, so an endpoint
 * forgotten here stays closed.
 */
@Component
public class AccessRules {

	/** Who may send a request. */
	public enum Kind {
		/** Also without a login. */
		PUBLIC,
		/** The needed role or a higher one. */
		ROLE,
		/** Nobody: the test page without the sim profile. */
		CLOSED
	}

	/** @param role null unless kind is ROLE */
	public record Access(Kind kind, Role role) {

		private static final Access PUBLIC = new Access(Kind.PUBLIC, null);
		private static final Access CLOSED = new Access(Kind.CLOSED, null);

		private static Access of(Role role) {
			return new Access(Kind.ROLE, role);
		}

	}

	private record Rule(RequestMatcher matcher, Access access) {
	}

	private static final Set<String> READING = Set.of("GET", "HEAD", "OPTIONS");

	private final List<Rule> rules = new ArrayList<>();

	public AccessRules(SimProperties sim) {
		// The login page and what it loads.
		for (String path : List.of("/login.html", "/css/map.css", "/css/login.css", "/js/theme.js", "/js/auth-logic.js",
				"/js/login.js", "/favicon.svg", "/error")) {
			add(null, path, Access.PUBLIC);
		}

		Access admin = Access.of(Role.YONETICI);
		for (String path : List.of("/api/users/**", "/actuator/**", "/v3/api-docs/**", "/v3/api-docs.yaml",
				"/swagger-ui/**", "/swagger-ui.html")) {
			add(null, path, admin);
		}

		Access test = sim.enabled() ? Access.of(Role.OPERATOR) : Access.CLOSED;
		for (String path : List.of("/test.html", "/js/test.js", "/css/test.css")) {
			add(null, path, test);
		}

		add(HttpMethod.POST, "/api/operations/*/approve", Access.of(Role.ONAYLAYICI));
		add(HttpMethod.POST, "/api/operations/*/reject", Access.of(Role.ONAYLAYICI));

		Access operator = Access.of(Role.OPERATOR);
		for (HttpMethod method : List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE)) {
			add(method, "/api/operations/**", operator);
			add(method, "/api/missions/**", operator);
		}
		add(HttpMethod.POST, "/api/drones/*/commands", operator);
		add(HttpMethod.POST, "/api/drones/*/route/preview", operator);
		add(HttpMethod.POST, "/api/alarms/*/ack", operator);
		// The zones (/api/geofences) need YONETICI to write, as everything else.
	}

	public Access access(HttpServletRequest request) {
		for (Rule rule : rules) {
			if (rule.matcher().matches(request)) {
				return rule.access();
			}
		}
		return Access.of(READING.contains(request.getMethod()) ? Role.IZLEYICI : Role.YONETICI);
	}

	/** @param method null: any */
	private void add(HttpMethod method, String pattern, Access access) {
		rules.add(new Rule(PathPatternRequestMatcher.withDefaults().matcher(method, pattern), access));
	}

}
