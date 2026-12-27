package com.otonomc3.core.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.otonomc3.core.security.Role;
import com.otonomc3.core.user.mapper.UserMapper;
import com.otonomc3.core.user.persistence.UserEntity;
import com.otonomc3.core.user.persistence.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** The rules about the administrators, with exactly the users of the test (the database may hold real ones). */
class UserServiceTest {

	private final UserRepository repository = mock(UserRepository.class);
	private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
	private final UserService service = new UserService(repository, new BCryptPasswordEncoder(4),
			Mappers.getMapper(UserMapper.class), publisher,
			Clock.fixed(Instant.parse("2026-12-27T12:00:00Z"), ZoneOffset.UTC));
	private final List<UserEntity> all = new ArrayList<>();

	@BeforeEach
	void setUp() {
		when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
		when(repository.findByRoleForUpdate(Role.YONETICI))
				.thenAnswer(invocation -> all.stream().filter(u -> u.getRole() == Role.YONETICI).toList());
	}

	@Test
	void nobodyTakesTheirOwnAdministratorRoleAway() {
		user(1, "ali", Role.YONETICI, true);
		user(2, "veli", Role.YONETICI, true);

		assertThatThrownBy(() -> service.changeRole(1, Role.OPERATOR, "ali")).isInstanceOf(UserConflictException.class)
				.hasMessageContaining("Kendi yönetici rolünüzü");
		assertThat(service.changeRole(2, Role.OPERATOR, "ali").role()).isEqualTo(Role.OPERATOR);
		verify(publisher).publishEvent(new UserAccessChangedEvent("veli"));
	}

	@Test
	void theLastEnabledAdministratorStays() {
		user(1, "ali", Role.YONETICI, true);
		user(2, "veli", Role.YONETICI, false);

		assertThatThrownBy(() -> service.setEnabled(1, false)).isInstanceOf(UserConflictException.class);
		assertThatThrownBy(() -> service.changeRole(1, Role.IZLEYICI, "baska")).isInstanceOf(UserConflictException.class);
		verify(repository, never()).save(any());

		service.setEnabled(2, true);
		assertThat(service.setEnabled(1, false).enabled()).isFalse();
	}

	@Test
	void anUnchangedValueEndsNoSession() {
		user(1, "ali", Role.OPERATOR, true);
		service.changeRole(1, Role.OPERATOR, "x");
		service.setEnabled(1, true);
		verify(publisher, never()).publishEvent(any());
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", "ab", "iki kelime", "ayşe", "a/b", "SYSTEM!" })
	void aBadNameIsRefused(String name) {
		assertThatThrownBy(() -> service.create(name, "yeterli-parola", Role.OPERATOR))
				.isInstanceOf(InvalidUserException.class);
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", "kisa123", "         ",
			"şşşşşşşşşşşşşşşşşşşşşşşşşşşşşşşşşşşşş" })
	void aBadPasswordIsRefusedWithoutRepeatingIt(String password) {
		assertThatThrownBy(() -> service.create("ayse", password, Role.OPERATOR))
				.isInstanceOf(InvalidUserException.class)
				.satisfies(e -> {
					if (password != null && !password.isBlank()) {
						assertThat(e.getMessage()).doesNotContain(password);
					}
				});
	}

	@Test
	void anUnknownUserAndATakenName() {
		assertThatThrownBy(() -> service.resetPassword(9, "yeterli-parola")).isInstanceOf(UserNotFoundException.class);
		when(repository.existsByUsername("ayse")).thenReturn(true);
		assertThatThrownBy(() -> service.create("AYSE", "yeterli-parola", Role.OPERATOR))
				.isInstanceOf(UserConflictException.class);
	}

	private void user(long id, String name, Role role, boolean enabled) {
		UserEntity user = new UserEntity();
		user.setId(id);
		user.setUsername(name);
		user.setRole(role);
		user.setEnabled(enabled);
		all.add(user);
		when(repository.findById(id)).thenReturn(Optional.of(user));
	}

}
