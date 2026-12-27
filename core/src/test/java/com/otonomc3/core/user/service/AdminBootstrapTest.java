package com.otonomc3.core.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;

import com.otonomc3.core.config.LoginProperties;
import com.otonomc3.core.security.Role;
import com.otonomc3.core.user.persistence.UserEntity;
import com.otonomc3.core.user.persistence.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/** The first administrator; the one written to the real database is rolled back. */
@SpringBootTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class AdminBootstrapTest {

	private static final String NAME = "test-ilk-yonetici";
	private static final String PASSWORD = "ilk-parola-degeri";

	@Autowired
	private UserService service;

	@Autowired
	private UserRepository users;

	@Autowired
	private PasswordEncoder encoder;

	@Test
	void theFirstAdministratorIsCreatedAndItsPasswordNeverLogged(CapturedOutput output) {
		new AdminBootstrap(emptyRepository(), service, properties(NAME, PASSWORD)).afterPropertiesSet();

		UserEntity admin = users.findByUsername(NAME).orElseThrow();
		assertThat(admin.getRole()).isEqualTo(Role.YONETICI);
		assertThat(admin.isEnabled()).isTrue();
		assertThat(admin.getPasswordHash()).startsWith("$2").isNotEqualTo(PASSWORD);
		assertThat(encoder.matches(PASSWORD, admin.getPasswordHash())).isTrue();
		assertThat(output.getAll()).contains("First administrator created").doesNotContain(PASSWORD, NAME);
		assertThat(properties(NAME, PASSWORD).toString()).doesNotContain(PASSWORD, NAME);
	}

	@Test
	void withAUserNothingIsCreatedAndNothingAskedFor() {
		UserRepository one = mock(UserRepository.class);
		when(one.count()).thenReturn(1L);
		UserService unused = mock(UserService.class);

		new AdminBootstrap(one, unused, properties("", "")).afterPropertiesSet();

		verifyNoInteractions(unused);
	}

	@ParameterizedTest
	@CsvSource({ "'', '', OTONOM_ADMIN_USERNAME", "yonetici, '', OTONOM_ADMIN_PASSWORD",
			"yonetici, '  ', OTONOM_ADMIN_PASSWORD", "yonetici, kisa-1, en az 8 karakter",
			"iki kelime, yeterli-parola, Kullanıcı adı" })
	void theCoreDoesNotStartWithoutAUsableOne(String username, String password, String reason) {
		new ApplicationContextRunner()
				.withBean(AdminBootstrap.class, emptyRepository(), service, properties(username, password))
				.run(context -> assertThat(context).hasFailed().getFailure().rootCause()
						.isInstanceOf(MissingAdminException.class).hasMessageContaining(reason)
						.satisfies(e -> assertThat(password.isBlank() || !e.getMessage().contains(password)).isTrue()));
	}

	@Test
	void theFailureSaysWhatToDo() {
		assertThat(SpringFactoriesLoader.forDefaultResourceLocation().load(FailureAnalyzer.class,
				(type, name, failure) -> {
				})).anyMatch(MissingAdminFailureAnalyzer.class::isInstance);

		FailureAnalysis analysis = new MissingAdminFailureAnalyzer().analyze(
				new IllegalStateException(new MissingAdminException("OTONOM_ADMIN_PASSWORD boş")));

		assertThat(analysis.getDescription()).isEqualTo("İlk yönetici oluşturulamadı: OTONOM_ADMIN_PASSWORD boş.");
		assertThat(analysis.getAction()).contains(".env", "OTONOM_ADMIN_USERNAME", "OTONOM_ADMIN_PASSWORD");
	}

	private static UserRepository emptyRepository() {
		UserRepository repository = mock(UserRepository.class);
		when(repository.count()).thenReturn(0L);
		return repository;
	}

	private static LoginProperties properties(String username, String password) {
		return new LoginProperties(username, password, true, 5, Duration.ofMinutes(5));
	}

}
