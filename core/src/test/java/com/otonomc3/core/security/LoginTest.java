package com.otonomc3.core.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import com.otonomc3.core.user.persistence.UserEntity;
import com.otonomc3.core.user.persistence.UserRepository;
import com.otonomc3.core.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/** Login, lock and logout against the real database; everything is rolled back. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LoginTest {

	private static final String NAME = "test-giris";
	private static final String PASSWORD = "dogru-parola";

	static final class MovableClock extends Clock {

		Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

	}

	private static final MovableClock CLOCK = new MovableClock();

	@TestBean
	private Clock clock;

	static Clock clock() {
		return CLOCK;
	}

	@Autowired
	private MockMvc mvc;

	@Autowired
	private UserService service;

	@Autowired
	private UserRepository users;

	private long id;

	@BeforeEach
	void createUser() {
		id = service.create(NAME, PASSWORD, Role.OPERATOR).id();
	}

	@Test
	void aLoginGivesASessionWithTheUserAndTheRole() throws Exception {
		MockHttpSession session = (MockHttpSession) login(" Test-GIRIS ", PASSWORD).andExpect(status().isOk())
				.andExpect(jsonPath("$.username").value(NAME))
				.andExpect(jsonPath("$.role").value("OPERATOR"))
				.andReturn().getRequest().getSession(false);

		mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk())
				.andExpect(jsonPath("$.username").value(NAME));
		assertThat(user().getLastLoginAt()).isEqualTo(CLOCK.now);

		mvc.perform(post("/logout").session(session).with(csrf())).andExpect(status().isNoContent());
		assertThat(session.isInvalid()).isTrue();
	}

	@Test
	void theLoginItselfNeedsTheCsrfToken() throws Exception {
		mvc.perform(post("/login").param("username", NAME).param("password", PASSWORD)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value(SecurityProblems.CSRF));
	}

	@Test
	void fiveWrongPasswordsLockForFiveMinutes() throws Exception {
		for (int i = 0; i < 4; i++) {
			login(NAME, "yanlis").andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.detail").value(LoginHandler.WRONG));
		}
		login(NAME, "yanlis").andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.detail").value(containsString("5 dk sonra")));
		Instant lockedUntil = CLOCK.now.plus(Duration.ofMinutes(5));
		assertThat(user().getLockedUntil()).isEqualTo(lockedUntil);

		// Neither the right password nor more wrong ones change anything while it is locked.
		CLOCK.now = CLOCK.now.plus(Duration.ofMinutes(4));
		login(NAME, PASSWORD).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.detail").value(containsString("1 dk sonra")));
		login(NAME, "yanlis").andExpect(status().isUnauthorized());
		assertThat(user().getLockedUntil()).isEqualTo(lockedUntil);

		CLOCK.now = lockedUntil;
		login(NAME, "yanlis").andExpect(jsonPath("$.detail").value(LoginHandler.WRONG));
		login(NAME, PASSWORD).andExpect(status().isOk());
		assertThat(user().getFailedAttempts()).isZero();
	}

	@Test
	void aLoginStartsTheCountAgain() throws Exception {
		for (int round = 0; round < 2; round++) {
			for (int i = 0; i < 4; i++) {
				login(NAME, "yanlis").andExpect(status().isUnauthorized());
			}
			login(NAME, PASSWORD).andExpect(status().isOk());
		}
	}

	@Test
	void anUnknownAndADisabledUserLookLikeAWrongPassword() throws Exception {
		login("boyle-biri-yok", PASSWORD).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.detail").value(LoginHandler.WRONG));
		service.setEnabled(id, false);
		login(NAME, PASSWORD).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.detail").value(LoginHandler.WRONG));
	}

	@Test
	void aNewPasswordUnlocksAndReplacesTheOldOne() throws Exception {
		for (int i = 0; i < 5; i++) {
			login(NAME, "yanlis");
		}
		service.resetPassword(id, "yeni-parola");

		login(NAME, PASSWORD).andExpect(status().isUnauthorized());
		login(NAME, "yeni-parola").andExpect(status().isOk());
	}

	private ResultActions login(String username, String password) throws Exception {
		return mvc.perform(post("/login").param("username", username).param("password", password).with(csrf()));
	}

	private UserEntity user() {
		return users.findByUsername(NAME).orElseThrow();
	}

}
