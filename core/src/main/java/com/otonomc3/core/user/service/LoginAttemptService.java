package com.otonomc3.core.user.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.otonomc3.core.config.LoginProperties;
import com.otonomc3.core.user.persistence.UserEntity;
import com.otonomc3.core.user.persistence.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Counts wrong passwords and locks the account; in the database, so a restart does not unlock it. */
@Slf4j
@Service
public class LoginAttemptService {

	private final UserRepository users;
	private final LoginProperties properties;
	private final Clock clock;

	public LoginAttemptService(UserRepository users, LoginProperties properties, Clock clock) {
		this.users = users;
		this.properties = properties;
		this.clock = clock;
	}

	/** @return until when the account is locked now, or null (also for an unknown name) */
	@Transactional
	public Instant failed(String username) {
		UserEntity user = users.findByUsernameForUpdate(UserRules.normalize(username)).orElse(null);
		if (user == null) {
			return null;
		}
		Instant now = now();
		if (!user.isLockedAt(now)) {
			user.setLockedUntil(null);
			user.setFailedAttempts(user.getFailedAttempts() + 1);
			if (user.getFailedAttempts() >= properties.maxFailedAttempts()) {
				user.setFailedAttempts(0);
				user.setLockedUntil(now.plus(properties.lockDuration()));
				log.warn("User #{} locked until {} after {} wrong passwords", user.getId(), user.getLockedUntil(),
						properties.maxFailedAttempts());
			}
			users.save(user);
		}
		return user.getLockedUntil();
	}

	@Transactional
	public void succeeded(String username) {
		users.findByUsernameForUpdate(username).ifPresent(user -> {
			user.setFailedAttempts(0);
			user.setLockedUntil(null);
			user.setLastLoginAt(now());
			users.save(user);
		});
	}

	/** Until when the account is locked, or null. */
	public Instant lockedUntil(String username) {
		return users.findByUsername(UserRules.normalize(username)).filter(user -> user.isLockedAt(now()))
				.map(UserEntity::getLockedUntil).orElse(null);
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS);
	}

}
