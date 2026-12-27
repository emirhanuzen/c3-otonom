package com.otonomc3.core.operation.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.otonomc3.core.mission.persistence.MissionEntity;
import com.otonomc3.core.mission.persistence.MissionRepository;
import com.otonomc3.core.mission.service.MissionNotFoundException;
import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.service.DroneAlreadyInOperationException;
import com.otonomc3.core.operation.service.DroneBusyException;
import com.otonomc3.core.operation.service.OperationAction;
import com.otonomc3.core.operation.service.OperationDroneNotFoundException;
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
 * deleted afterwards. Drone ids 9001.. are used; OperationService alone sends nothing to any drone.
 */
@SpringBootTest
class OperationPersistenceTest {

	@Autowired
	private OperationService service;

	@Autowired
	private OperationRepository repository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private MissionRepository missionRepository;

	private final List<Long> created = new ArrayList<>();
	private final List<Long> createdMissions = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		created.stream().filter(repository::existsById).forEach(repository::deleteById);
		createdMissions.stream().filter(missionRepository::existsById).forEach(missionRepository::deleteById);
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

		OperationDto started = service.transition(approved(id), OperationAction.START);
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
		OperationDto active = service.transition(approved(create("Aktif").id()), OperationAction.START);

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
				service.transition(approved(id), OperationAction.START);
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

	@Test
	void dronesAreStoredWithTheirMissions() {
		long id = create("Şafak").id();
		long mission = mission();

		service.addDrone(id, new OperationDroneRequestDto(9002, null));
		OperationDto operation = service.addDrone(id, new OperationDroneRequestDto(9001, mission));

		assertThat(service.find(id)).isEqualTo(operation);
		assertThat(service.findAll("PLANNED")).contains(operation);
		assertThat(operation.drones()).extracting(OperationDroneDto::droneId).containsExactly(9001, 9002);
		assertThat(operation.drones()).extracting(OperationDroneDto::missionId).containsExactly(mission, null);
		assertThatThrownBy(() -> service.addDrone(id, new OperationDroneRequestDto(9001, null)))
				.isInstanceOf(DroneAlreadyInOperationException.class);
		assertThatThrownBy(() -> service.addDrone(id, new OperationDroneRequestDto(9003, Long.MAX_VALUE)))
				.isInstanceOf(MissionNotFoundException.class);

		// Without its mission the drone stays, as a spare.
		missionRepository.deleteById(mission);
		assertThat(service.find(id).drones()).extracting(OperationDroneDto::missionId).containsExactly(null, null);

		assertThat(service.removeDrone(id, 9002).drones()).extracting(OperationDroneDto::droneId).containsExactly(9001);
		assertThatThrownBy(() -> service.removeDrone(id, 9002)).isInstanceOf(OperationDroneNotFoundException.class);
		service.delete(id);
		assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM operation_drone WHERE operation_id = ?",
				Integer.class, id)).isZero();
	}

	@Test
	void aDroneIsInOneRunningOperationAtMost() {
		long first = create("Şafak").id();
		long second = create("Alaca").id();
		// Planned operations may share a drone.
		service.addDrone(first, new OperationDroneRequestDto(9001, null));
		service.addDrone(second, new OperationDroneRequestDto(9001, null));
		service.transition(approved(first), OperationAction.START);
		service.transition(first, OperationAction.PAUSE);

		assertThatThrownBy(() -> service.transition(approved(second), OperationAction.START))
				.isInstanceOf(DroneBusyException.class).hasMessageContaining("IHA-9001 (\"Şafak\")");
		assertThat(service.find(second).status()).isEqualTo(OperationStatus.ONAYLANDI);

		// The list of an approved operation is fixed; taking the approval back opens it again.
		service.reject(second, "Ayşe", "İHA değişecek");
		service.removeDrone(second, 9001);
		service.transition(approved(second), OperationAction.START);
		assertThatThrownBy(() -> service.addDrone(second, new OperationDroneRequestDto(9001, null)))
				.isInstanceOf(DroneBusyException.class);

		// Free again once the first operation has ended.
		service.transition(first, OperationAction.ABORT);
		assertThat(service.addDrone(second, new OperationDroneRequestDto(9001, null)).drones()).hasSize(1);
	}

	/** Two operations with the same drone started at once: the common lock lets only one of them start. */
	@Test
	void simultaneousStartsCannotShareADrone() throws Exception {
		try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
			for (int i = 0; i < 10; i++) {
				List<Callable<Boolean>> starts = new ArrayList<>();
				for (long id : List.of(create("Bir").id(), create("İki").id())) {
					service.addDrone(id, new OperationDroneRequestDto(9100 + i, null));
					starts.add(() -> {
						try {
							service.transition(approved(id), OperationAction.START);
							return true;
						} catch (DroneBusyException e) {
							return false;
						}
					});
				}
				int won = 0;
				for (Future<Boolean> result : executor.invokeAll(starts)) {
					won += result.get() ? 1 : 0;
				}
				assertThat(won).isEqualTo(1);
			}
		}
	}

	private long mission() {
		MissionEntity mission = new MissionEntity();
		mission.setName("Test");
		mission.setWaypoints("[{\"lat\":25.0,\"lon\":25.0,\"alt\":100},{\"lat\":25.01,\"lon\":25.0,\"alt\":100}]");
		mission.setCreatedAt(Instant.now());
		mission.setUpdatedAt(Instant.now());
		long id = missionRepository.save(mission).getId();
		createdMissions.add(id);
		return id;
	}

	private OperationDto create(String name) {
		OperationDto operation = service.create(new OperationRequestDto(name, "Test"));
		created.add(operation.id());
		return operation;
	}

	/** Approves without the log rows of submit and approve. */
	private long approved(long id) {
		jdbcTemplate.update("UPDATE operation SET status = 'ONAYLANDI' WHERE id = ? AND status = 'PLANNED'", id);
		return id;
	}

}
