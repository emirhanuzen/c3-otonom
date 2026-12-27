package com.otonomc3.core.security;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The answers of the filter chain itself: 401 and 403 as ProblemDetail in Turkish, like ApiExceptionHandler's. A
 * page asked for without a login goes to the login page instead, which comes back to it.
 */
@Component
public class SecurityProblems implements AuthenticationEntryPoint, AccessDeniedHandler {

	static final String LOGIN_PAGE = "/login.html";
	static final String LOGIN_NEEDED = "Oturum açılmamış ya da oturumun süresi dolmuş; yeniden giriş yapın";
	static final String CSRF = "Güvenlik belirteci (CSRF) eksik ya da eski; sayfayı yenileyip yeniden deneyin";
	static final String TEST_PAGE_CLOSED = "Test sayfası yalnız simülasyon (sim) profilinde açılır";

	private final AccessRules rules;
	private final JsonMapper jsonMapper;

	public SecurityProblems(AccessRules rules, JsonMapper jsonMapper) {
		this.rules = rules;
		this.jsonMapper = jsonMapper;
	}

	/** "Bu işlem için ONAYLAYICI rolü gerekir". */
	public static String roleNeeded(Role role) {
		return "Bu işlem için " + role.label() + " rolü gerekir";
	}

	@Override
	public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
			throws IOException {
		if (isPage(request)) {
			String query = request.getQueryString() == null ? "" : "?" + request.getQueryString();
			response.sendRedirect(LOGIN_PAGE + "?next="
					+ URLEncoder.encode(request.getRequestURI() + query, StandardCharsets.UTF_8));
			return;
		}
		write(response, problem(HttpStatus.UNAUTHORIZED, "Login required", LOGIN_NEEDED));
	}

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
			throws IOException {
		if (e instanceof CsrfException) {
			if (CurrentUser.name() == null && !"/login".equals(path(request))) {
				commence(request, response, null);
				return;
			}
			write(response, problem(HttpStatus.FORBIDDEN, "Invalid CSRF token", CSRF));
			return;
		}
		AccessRules.Access access = rules.access(request);
		if (access.role() == null) {
			write(response, problem(HttpStatus.FORBIDDEN, "Closed", TEST_PAGE_CLOSED));
			return;
		}
		ProblemDetail problem = problem(HttpStatus.FORBIDDEN, "Role required", roleNeeded(access.role()));
		problem.setProperty("requiredRole", access.role());
		write(response, problem);
	}

	static ProblemDetail problem(HttpStatus status, String title, String detail) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setTitle(title);
		return problem;
	}

	void write(HttpServletResponse response, ProblemDetail problem) throws IOException {
		response.setStatus(problem.getStatus());
		write(response, MediaType.APPLICATION_PROBLEM_JSON_VALUE, problem);
	}

	void write(HttpServletResponse response, String contentType, Object body) throws IOException {
		response.setContentType(contentType);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter().write(jsonMapper.writeValueAsString(body));
	}

	private static String path(HttpServletRequest request) {
		return request.getRequestURI().substring(request.getContextPath().length());
	}

	/** A browser opening a page; scripts and the WebSocket get the 401. */
	private static boolean isPage(HttpServletRequest request) {
		String path = path(request);
		return "GET".equals(request.getMethod()) && !path.startsWith("/api/") && !path.equals("/ws")
				&& (path.equals("/") || path.endsWith(".html"));
	}

}
