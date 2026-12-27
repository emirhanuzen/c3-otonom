package com.otonomc3.core.operation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import com.otonomc3.core.config.OperationProperties;
import com.otonomc3.core.mission.persistence.MissionRepository;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationApprovalDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationScheduleDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.mapper.OperationMapperImpl;
import com.otonomc3.core.operation.persistence.OperationDroneRepository;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class OperationServiceTest {

	private static final long ID = 7;
	private static final Instant CREATED = Instant.parse("2026-12-21T08:00:00Z");
	private static final Instant STARTED = Instant.parse("2026-12-21T09:00:00Z");
	private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");

	@Mock
	private OperationRepository repository;

	@Mock
	private OperationDroneRepository drones;

	@Mock
	private MissionRepository missions;

	@Mock
	private ApplicationEventPublisher eventPublisher;

	private OperationService service;

	@BeforeEach
	void setUp() {
		service = new OperationService(repository, drones, missions, new OperationMapperImpl(), eventPublisher,
				Clock.fixed(NOW, ZoneOffset.UTC),
				new OperationProperties(Duration.ofMinutes(15), 30, 3));
		lenient().when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
	}

	@Test
	void createIsPlannedWithTheClocksTime() {
		OperationDto created = service.create(new OperationRequestDto("  Şafak ", " Gözetleme "));

		assertThat(created).isEqualTo(new OperationDto(null, "Şafak", "Gözetleme", OperationStatus.PLANNED, null, null,
				NOW, NOW, List.of(),
				new OperationScheduleDto(null, null, false, null, List.of(), null),
				new OperationApprovalDto(null, null, null, null, null, null, null)));
	}

	@Test
	void blankObjectiveIsStoredAsNone() {
		assertThat(service.create(new OperationRequestDto("Şafak", "  ")).objective()).isNull();
	}

	@Test
	void startSetsStartedAtOnly() {
		stored(OperationStatus.ONAYLANDI);

		OperationDto started = service.transition(ID, OperationAction.START);

		assertThat(started.status()).isEqualTo(OperationStatus.ACTIVE);
		assertThat(started.startedAt()).isEqualTo(NOW);
		assertThat(started.endedAt()).isNull();
		assertThat(started.updatedAt()).isEqualTo(NOW);
		assertThat(started.createdAt()).isEqualTo(CREATED);
	}

	@Test
	void pauseAndResumeKeepStartedAt() {
		stored(OperationStatus.ACTIVE);

		OperationDto paused = service.transition(ID, OperationAction.PAUSE);
		OperationDto resumed = service.transition(ID, OperationAction.RESUME);

		assertThat(paused.status()).isEqualTo(OperationStatus.PAUSED);
		assertThat(resumed.status()).isEqualTo(OperationStatus.ACTIVE);
		assertThat(List.of(paused, resumed)).allSatisfy(operation -> {
			assertThat(operation.startedAt()).isEqualTo(STARTED);
			assertThat(operation.endedAt()).isNull();
			assertThat(operation.updatedAt()).isEqualTo(NOW);
		});
	}

	@ParameterizedTest
	@EnumSource(value = OperationAction.class, names = { "COMPLETE", "ABORT" })
	void endingSetsEndedAtAndKeepsStartedAt(OperationAction action) {
		stored(OperationStatus.PAUSED);

		OperationDto ended = service.transition(ID, action);

		assertThat(ended.startedAt()).isEqualTo(STARTED);
		assertThat(ended.endedAt()).isEqualTo(NOW);
	}

	/** Every pair of the table through the service: carried out, or refused without a change. */
	@ParameterizedTest(name = "{0} + {1} -> {2}")
	@MethodSource("com.otonomc3.core.operation.service.OperationRulesTest#table")
	void transitionsFollowTheTable(OperationStatus from, OperationAction action, OperationStatus expected) {
		OperationEntity entity = stored(from);

		if (expected != null) {
			assertThat(service.transition(ID, action).status()).isEqualTo(expected);
			return;
		}
		assertThatThrownBy(() -> service.transition(ID, action)).isInstanceOfSatisfying(OperationStateException.class,
				e -> {
					assertThat(e.getOperationId()).isEqualTo(ID);
					assertThat(e.getStatus()).isEqualTo(from);
				});
		assertThat(entity.getStatus()).isEqualTo(from);
		assertThat(entity.getUpdatedAt()).isEqualTo(CREATED);
		verify(repository, never()).save(any());
	}

	@Test
	void refusalSaysWhyInTurkish() {
		stored(OperationStatus.COMPLETED);

		assertThatThrownBy(() -> service.transition(ID, OperationAction.START))
				.hasMessage("Operasyon başlatılamaz: durumu \"tamamlandı\"");
	}

	@Test
	void plannedOperationCanBeEditedAndDeleted() {
		OperationEntity entity = stored(OperationStatus.PLANNED);

		OperationDto updated = service.update(ID, new OperationRequestDto("Alaca", null));
		service.delete(ID);

		assertThat(updated.name()).isEqualTo("Alaca");
		assertThat(updated.objective()).isNull();
		assertThat(updated.createdAt()).isEqualTo(CREATED);
		assertThat(updated.updatedAt()).isEqualTo(NOW);
		verify(repository).delete(entity);
	}

	@ParameterizedTest
	@EnumSource(value = OperationStatus.class, names = "PLANNED", mode = EnumSource.Mode.EXCLUDE)
	void otherOperationsCannotBeEditedOrDeleted(OperationStatus status) {
		OperationEntity entity = stored(status);

		assertThatThrownBy(() -> service.update(ID, new OperationRequestDto("Alaca", null)))
				.isInstanceOf(OperationStateException.class).hasMessageContaining("düzenlenemez");
		assertThatThrownBy(() -> service.delete(ID))
				.isInstanceOf(OperationStateException.class).hasMessageContaining("silinemez");
		assertThat(entity.getName()).isEqualTo("Şafak");
		verify(repository, never()).save(any());
		verify(repository, never()).delete(any());
	}

	@ParameterizedTest
	@EnumSource(value = OperationStatus.class, names = { "ONAY_BEKLIYOR", "ONAYLANDI", "COMPLETED", "ABORTED" })
	void dronesCannotChangeAfterSubmitOrEnd(OperationStatus status) {
		stored(status);

		assertThatThrownBy(() -> service.addDrone(ID, new OperationDroneRequestDto(1, null)))
				.isInstanceOf(OperationStateException.class).hasMessageContaining("İHA listesi değiştirilemez");
		assertThatThrownBy(() -> service.removeDrone(ID, 1)).isInstanceOf(OperationStateException.class);
		verify(drones, never()).save(any());
		verify(drones, never()).delete(any());
	}

	@Test
	void unknownOperationIsNotFound() {
		OperationRequestDto request = new OperationRequestDto("Alaca", null);

		assertThatThrownBy(() -> service.find(ID)).isInstanceOf(OperationNotFoundException.class);
		assertThatThrownBy(() -> service.update(ID, request)).isInstanceOf(OperationNotFoundException.class);
		assertThatThrownBy(() -> service.delete(ID)).isInstanceOf(OperationNotFoundException.class);
		assertThatThrownBy(() -> service.transition(ID, OperationAction.START))
				.isInstanceOf(OperationNotFoundException.class);
	}

	@Test
	void listIsFilteredByStatus() {
		OperationEntity active = entity(OperationStatus.ACTIVE);
		when(repository.findByStatusOrderByIdAsc(OperationStatus.ACTIVE)).thenReturn(List.of(active));
		when(repository.findAllByOrderByIdAsc()).thenReturn(List.of(entity(OperationStatus.PLANNED), active));

		assertThat(service.findAll("ACTIVE")).extracting(OperationDto::status).containsExactly(OperationStatus.ACTIVE);
		assertThat(service.findAll(null)).hasSize(2);
		assertThatThrownBy(() -> service.findAll("UCUYOR")).isInstanceOf(InvalidOperationQueryException.class)
				.hasMessageContaining("UCUYOR").hasMessageContaining("PLANNED");
	}

	private OperationEntity stored(OperationStatus status) {
		OperationEntity entity = entity(status);
		when(repository.findByIdForUpdate(ID)).thenReturn(Optional.of(entity));
		return entity;
	}

	private static OperationEntity entity(OperationStatus status) {
		OperationEntity entity = new OperationEntity();
		entity.setId(ID);
		entity.setName("Şafak");
		entity.setStatus(status);
		entity.setStartedAt(status == OperationStatus.PLANNED ? null : STARTED);
		entity.setCreatedAt(CREATED);
		entity.setUpdatedAt(CREATED);
		return entity;
	}

}
