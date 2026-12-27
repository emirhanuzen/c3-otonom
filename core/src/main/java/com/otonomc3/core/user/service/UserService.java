package com.otonomc3.core.user.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.otonomc3.core.security.Role;
import com.otonomc3.core.user.dto.UserDto;
import com.otonomc3.core.user.mapper.UserMapper;
import com.otonomc3.core.user.persistence.UserEntity;
import com.otonomc3.core.user.persistence.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The administrators' work on the users. A change of somebody's rights ends that user's sessions
 * ({@link UserAccessChangedEvent}). There is always an enabled administrator left.
 */
@Slf4j
@Service
public class UserService {

	private final UserRepository users;
	private final PasswordEncoder passwordEncoder;
	private final UserMapper mapper;
	private final ApplicationEventPublisher eventPublisher;
	private final Clock clock;

	public UserService(UserRepository users, PasswordEncoder passwordEncoder, UserMapper mapper,
			ApplicationEventPublisher eventPublisher, Clock clock) {
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.mapper = mapper;
		this.eventPublisher = eventPublisher;
		this.clock = clock;
	}

	/** By name. */
	public List<UserDto> findAll() {
		return users.findAllByOrderByUsernameAsc().stream().map(mapper::toDto).toList();
	}

	/**
	 * @throws InvalidUserException  when the name, the password or the role breaks a rule
	 * @throws UserConflictException when the name is taken
	 */
	@Transactional
	public UserDto create(String username, String password, Role role) {
		String name = UserRules.checkUsername(username);
		UserRules.checkPassword(password);
		if (role == null) {
			throw new InvalidUserException("Rol seçilmeli");
		}
		if (users.existsByUsername(name)) {
			throw new UserConflictException("\"" + name + "\" adında bir kullanıcı var");
		}
		UserEntity user = new UserEntity();
		Instant now = now();
		user.setUsername(name);
		user.setPasswordHash(passwordEncoder.encode(password));
		user.setRole(role);
		user.setEnabled(true);
		user.setCreatedAt(now);
		user.setUpdatedAt(now);
		UserDto created = mapper.toDto(users.save(user));
		log.info("User #{} created with role {}", created.id(), role);
		return created;
	}

	/** @param actor the administrator doing it */
	@Transactional
	public UserDto changeRole(long id, Role role, String actor) {
		List<UserEntity> admins = users.findByRoleForUpdate(Role.YONETICI);
		UserEntity user = user(id);
		if (user.getRole() == role) {
			return mapper.toDto(user);
		}
		if (user.getRole() == Role.YONETICI) {
			if (user.getUsername().equals(actor)) {
				throw new UserConflictException("Kendi yönetici rolünüzü kaldıramazsınız");
			}
			checkNotLastAdmin(admins, user);
		}
		user.setRole(role);
		return changed(user, "role " + role);
	}

	@Transactional
	public UserDto setEnabled(long id, boolean enabled) {
		List<UserEntity> admins = users.findByRoleForUpdate(Role.YONETICI);
		UserEntity user = user(id);
		if (user.isEnabled() == enabled) {
			return mapper.toDto(user);
		}
		if (!enabled && user.getRole() == Role.YONETICI) {
			checkNotLastAdmin(admins, user);
		}
		user.setEnabled(enabled);
		return changed(user, enabled ? "enabled" : "disabled");
	}

	/** Also unlocks the account. */
	@Transactional
	public UserDto resetPassword(long id, String password) {
		UserRules.checkPassword(password);
		UserEntity user = user(id);
		user.setPasswordHash(passwordEncoder.encode(password));
		user.setFailedAttempts(0);
		user.setLockedUntil(null);
		return changed(user, "password reset");
	}

	private UserDto changed(UserEntity user, String what) {
		user.setUpdatedAt(now());
		UserDto changed = mapper.toDto(users.save(user));
		log.info("User #{}: {}", user.getId(), what);
		eventPublisher.publishEvent(new UserAccessChangedEvent(user.getUsername()));
		return changed;
	}

	private static void checkNotLastAdmin(List<UserEntity> admins, UserEntity user) {
		if (user.isEnabled() && admins.stream().noneMatch(admin -> admin.isEnabled()
				&& !admin.getUsername().equals(user.getUsername()))) {
			throw new UserConflictException("Son etkin yönetici pasifleştirilemez ve rolü değiştirilemez");
		}
	}

	private UserEntity user(long id) {
		return users.findById(id).orElseThrow(() -> new UserNotFoundException(id));
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS);
	}

}
