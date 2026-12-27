package com.otonomc3.core.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Login (otonom.login.*, docs/design/yetkilendirme.md). Not @Validated on purpose: a failed validation prints the
 * value, and one of them is a password; AdminBootstrap checks them.
 *
 * @param adminUsername     the first administrator, created only while there is no user at all
 * @param adminPassword     its password
 * @param adminBootstrap    false: no first administrator is created or asked for (the tests)
 * @param maxFailedAttempts wrong passwords in a row until the account is locked
 * @param lockDuration      how long it is
 */
@ConfigurationProperties("otonom.login")
public record LoginProperties(
		String adminUsername,
		String adminPassword,
		@DefaultValue("true") boolean adminBootstrap,
		@DefaultValue("5") int maxFailedAttempts,
		@DefaultValue("5m") Duration lockDuration) {

	/** Without the password. */
	@Override
	public String toString() {
		return "LoginProperties[adminBootstrap=" + adminBootstrap + ", maxFailedAttempts=" + maxFailedAttempts
				+ ", lockDuration=" + lockDuration + "]";
	}

}
