package com.otonomc3.core.security;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import com.otonomc3.core.user.dto.CurrentUserDto;
import com.otonomc3.core.user.service.LoginAttemptService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

/** Answers POST /login: the user (200) or the reason (401), and counts the wrong passwords. */
@Component
public class LoginHandler implements AuthenticationSuccessHandler, AuthenticationFailureHandler {

	static final String WRONG = "Kullanıcı adı ya da parola yanlış";
	static final String UNAVAILABLE = "Giriş şu an yapılamıyor; biraz sonra yeniden deneyin";

	private final LoginAttemptService attempts;
	private final SecurityProblems problems;
	private final Clock clock;

	public LoginHandler(LoginAttemptService attempts, SecurityProblems problems, Clock clock) {
		this.attempts = attempts;
		this.problems = problems;
		this.clock = clock;
	}

	@Override
	public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
			Authentication authentication) throws IOException {
		attempts.succeeded(authentication.getName());
		problems.write(response, MediaType.APPLICATION_JSON_VALUE, CurrentUserDto.of(authentication));
	}

	@Override
	public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException e) throws IOException {
		if (!(e instanceof BadCredentialsException || e instanceof LockedException || e instanceof DisabledException)) {
			// The database is away, for example: not the user's mistake.
			problems.write(response, SecurityProblems.problem(HttpStatus.SERVICE_UNAVAILABLE, "Login unavailable", UNAVAILABLE));
			return;
		}
		String username = request.getParameter("username");
		Instant lockedUntil = e instanceof BadCredentialsException ? attempts.failed(username)
				: attempts.lockedUntil(username);
		ProblemDetail problem = SecurityProblems.problem(HttpStatus.UNAUTHORIZED, "Login failed", WRONG);
		if (lockedUntil != null && !(e instanceof DisabledException)) {
			long minutes = Math.max(1, Duration.between(clock.instant(), lockedUntil).plusSeconds(59).toMinutes());
			problem.setTitle("Account locked");
			problem.setDetail("Çok sayıda hatalı deneme: hesap kilitli, " + minutes + " dk sonra yeniden deneyin");
			problem.setProperty("lockedUntil", lockedUntil);
		}
		problems.write(response, problem);
	}

}
