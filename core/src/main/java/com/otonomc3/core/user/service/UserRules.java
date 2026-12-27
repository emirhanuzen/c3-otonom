package com.otonomc3.core.user.service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/** What a user name and a password may look like. */
final class UserRules {

	static final int PASSWORD_MIN_LENGTH = 8;
	/** BCrypt looks at no more. */
	static final int PASSWORD_MAX_BYTES = 72;
	private static final Pattern USERNAME = Pattern.compile("[a-z0-9._-]{3,50}");

	private UserRules() {
	}

	/** Lower case and trimmed; "" for null. */
	static String normalize(String username) {
		return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
	}

	/** @return the normalized name */
	static String checkUsername(String username) {
		String name = normalize(username);
		if (!USERNAME.matcher(name).matches()) {
			throw new InvalidUserException("Kullanıcı adı 3-50 karakter olmalı ve yalnız a-z, 0-9, nokta, alt çizgi "
					+ "ve tire içermeli");
		}
		return name;
	}

	static void checkPassword(String password) {
		if (password == null || password.isBlank() || password.length() < PASSWORD_MIN_LENGTH) {
			throw new InvalidUserException("Parola en az " + PASSWORD_MIN_LENGTH + " karakter olmalı");
		}
		if (password.getBytes(StandardCharsets.UTF_8).length > PASSWORD_MAX_BYTES) {
			throw new InvalidUserException("Parola en fazla " + PASSWORD_MAX_BYTES
					+ " bayt olabilir (Türkçe harfler 2 bayt sayılır)");
		}
	}

}
