package com.otonomc3.core.security;

import java.util.function.Supplier;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Whose doing the current thread's work is: the logged in user of the request, or the one a background step was
 * started by ({@link #callAs}).
 */
public final class CurrentUser {

	private static final ThreadLocal<String> ACTING_FOR = new ThreadLocal<>();

	private CurrentUser() {
	}

	/** The username, or null when the core acts by itself. */
	public static String name() {
		String actingFor = ACTING_FOR.get();
		if (actingFor != null) {
			return actingFor;
		}
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		return authentication == null || !authentication.isAuthenticated()
				|| authentication instanceof AnonymousAuthenticationToken ? null : authentication.getName();
	}

	/**
	 * Runs a later step of something a user started, e.g. the upload after a launch's take-off. Calls must not be
	 * nested.
	 *
	 * @param username null: nobody, the core started it
	 */
	public static <T> T callAs(String username, Supplier<T> action) {
		ACTING_FOR.set(username);
		try {
			return action.get();
		} finally {
			ACTING_FOR.remove();
		}
	}

}
