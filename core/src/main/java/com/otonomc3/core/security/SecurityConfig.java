package com.otonomc3.core.security;

import com.otonomc3.core.config.LoginProperties;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.session.HttpSessionEventPublisher;

/**
 * Login with a form and a session cookie, CSRF protection and the roles of {@link AccessRules}
 * (docs/design/yetkilendirme.md). How long a session lives is server.servlet.session.timeout.
 */
@Configuration
@EnableConfigurationProperties(LoginProperties.class)
public class SecurityConfig {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, AccessRules rules, SecurityProblems problems,
			LoginHandler loginHandler, SessionRegistry sessionRegistry) {
		return http
				.authorizeHttpRequests(authorize -> authorize
						// The request before it was checked already ("/" is forwarded to index.html).
						.dispatcherTypeMatchers(DispatcherType.FORWARD, DispatcherType.ERROR).permitAll()
						.anyRequest().access((authentication, context) -> new AuthorizationDecision(
								isAllowed(rules.access(context.getRequest()), authentication.get()))))
				// The token goes to the page as the XSRF-TOKEN cookie and comes back as the X-XSRF-TOKEN header.
				.csrf(CsrfConfigurer::spa)
				.formLogin(login -> login
						.loginPage(SecurityProblems.LOGIN_PAGE)
						.loginProcessingUrl("/login")
						.successHandler(loginHandler)
						.failureHandler(loginHandler))
				.logout(logout -> logout
						.logoutUrl("/logout")
						.logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
				.exceptionHandling(exceptions -> exceptions
						.authenticationEntryPoint(problems)
						.accessDeniedHandler(problems))
				// Any number of sessions; the registry is there so that UserSessions can end them.
				.sessionManagement(session -> session
						.maximumSessions(-1)
						.sessionRegistry(sessionRegistry)
						.expiredSessionStrategy(event -> problems.commence(event.getRequest(), event.getResponse(), null)))
				// login.html comes back to the page by itself (?next=); no session for somebody without a login.
				.requestCache(cache -> cache.requestCache(new NullRequestCache()))
				.build();
	}

	private static boolean isAllowed(AccessRules.Access access, Authentication authentication) {
		return switch (access.kind()) {
			case PUBLIC -> true;
			case CLOSED -> false;
			case ROLE -> {
				Role role = authentication == null || !authentication.isAuthenticated() ? null : Role.of(authentication);
				yield role != null && role.includes(access.role());
			}
		};
	}

	@Bean
	PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	SessionRegistry sessionRegistry() {
		return new SessionRegistryImpl();
	}

	/** Tells the registry and WebSocketSessions about sessions that ended. */
	@Bean
	HttpSessionEventPublisher httpSessionEventPublisher() {
		return new HttpSessionEventPublisher();
	}

}
