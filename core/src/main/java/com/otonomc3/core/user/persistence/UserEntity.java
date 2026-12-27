package com.otonomc3.core.user.persistence;

import java.time.Instant;

import com.otonomc3.core.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Somebody who can log in; the schema is in db/migration/V17__create_app_user.sql. */
@Entity
@Table(name = "app_user")
@Getter
@Setter
@NoArgsConstructor
public class UserEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** Lower case. */
	@Column(name = "username", nullable = false, length = 50)
	private String username;

	@Column(name = "password_hash", nullable = false, length = 100)
	private String passwordHash;

	@Enumerated(EnumType.STRING)
	@Column(name = "role", nullable = false, length = 16)
	private Role role;

	@Column(name = "enabled", nullable = false)
	private boolean enabled;

	/** Wrong passwords in a row since the last login or lock. */
	@Column(name = "failed_attempts", nullable = false)
	private int failedAttempts;

	/** Null or past: not locked. */
	@Column(name = "locked_until", columnDefinition = "timestamptz")
	private Instant lockedUntil;

	@Column(name = "last_login_at", columnDefinition = "timestamptz")
	private Instant lastLoginAt;

	@Column(name = "created_at", nullable = false, columnDefinition = "timestamptz")
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false, columnDefinition = "timestamptz")
	private Instant updatedAt;

	public boolean isLockedAt(Instant now) {
		return lockedUntil != null && now.isBefore(lockedUntil);
	}

}
