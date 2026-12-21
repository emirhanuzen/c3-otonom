package com.otonomc3.core.operation.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.service.OperationAction;
import com.otonomc3.core.operation.service.OperationService;
import com.otonomc3.core.operation.service.OperationStateException;
import com.otonomc3.core.operation.service.OperationStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Operations in the real PostGIS database (docker compose up postgis); the test's operations are
 * deleted afterwards.
 */
@SpringBootTest
class OperationPersistenceTest {

	@Autowired
	private OperationService service;

	@Autowired
	private OperationRepository repository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	private final List<Long> created = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		created.stream().filter(repository::existsById).forEach(repository::deleteById);
	}

	@Test
	void crudKeepsTheFields() {
		OperationDto operation = create("Şafak");

		assertThat(service.find(operation.id())).isEqualTo(operation);
		assertThat(service.findAll(null)).contains(operation);

		OperationDto updated = service.update(operation.id(), new OperationRequestDto("Alaca", null));
		assertThat(service.find(operation.id())).isEqualTo(updated);
		assertThat(updated.name()).isEqualTo("Alaca");
		assertThat(updated.objective()).isNull();
		assertThat(updated.createdAt()).isEqualTo(operation.createdAt());

		service.delete(operation.id());
		assertThat(repository.existsById(operation.id())).isFalse();
	}

	@Test
	void lifeCycleIsStored() {
		long id = create("Şafak").id();

		OperationDto started = service.transition(id, OperationAction.START);
		assertThat(service.find(id)).isEqualTo(started);
		assertThat(started.startedAt()).isNotNull();

		service.transition(id, OperationAction.PAUSE);
		service.transition(id, OperationAction.RESUME);
		OperationDto completed = service.transition(id, OperationAction.COMPLETE);

		assertThat(service.find(id)).isEqualTo(completed);
		assertThat(completed.startedAt()).isEqualTo(started.startedAt());
		assertThat(completed.endedAt()).isAfterOrEqualTo(completed.startedAt());
		assertThatThrownBy(() -> service.delete(id)).isInstanceOf(OperationStateException.class);
		assertThat(repository.existsById(id)).isTrue();
	}

	@Test
	void statusFilterFindsOnlyThatStatus() {
		OperationDto planned = create("Planlı");
		OperationDto active = service.transition(create("Aktif").id(), OperationAction.START);

		assertThat(service.findAll("ACTIVE")).contains(active)
				.allMatch(operation -> operation.status() == OperationStatus.ACTIVE);
		assertThat(service.findAll("PLANNED")).contains(planned)
				.allMatch(operation -> operation.status() == OperationStatus.PLANNED);
	}

	@Test
	void statusIsStoredByNameAndCheckedByTheDatabase() {
		long id = create("Şafak").id();

		assertThat(jdbcTemplate.queryForObject("SELECT status FROM operation WHERE id = ?", String.class, id))
				.isEqualTo("PLANNED");
		assertThatThrownBy(() -> jdbcTemplate.update("UPDATE operation SET status = 'UCUYOR' WHERE id = ?", id))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	/** The row lock: of simultaneous starts exactly one wins, the others are refused. */
	@Test
	void onlyOneOfSimultaneousStartsWins() throws Exception {
		long id = create("Şafak").id();
		Callable<Boolean> start = () -> {
			try {
				service.transition(id, OperationAction.START);
				return true;
			} catch (OperationStateException e) {
				return false;
			}
		};

		int won = 0;
		try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
			for (Future<Boolean> result : executor.invokeAll(List.of(start, start, start, start))) {
				won += result.get() ? 1 : 0;
			}
		}

		assertThat(won).isEqualTo(1);
	}

	private OperationDto create(String name) {
		OperationDto operation = service.create(new OperationRequestDto(name, "Test"));
		created.add(operation.id());
		return operation;
	}

}
