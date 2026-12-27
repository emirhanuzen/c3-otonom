package com.otonomc3.core.operation.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandNotAllowedException;
import com.otonomc3.core.command.service.CommandRules;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.command.service.DroneNotOnlineException;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.DroneNotFoundException;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.drone.service.Telemetry;
import com.otonomc3.core.mission.dto.MissionLaunchDto;
import com.otonomc3.core.mission.persistence.DroneMissionEntity;
import com.otonomc3.core.mission.service.DroneMissionService;
import com.otonomc3.core.mission.service.MissionLaunchService;
import com.otonomc3.core.mission.service.MissionLaunchService.CancelledLaunch;
import com.otonomc3.core.mission.service.MissionLaunchStatus;
import com.otonomc3.core.operation.dto.OperationChangeDto;
import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationDroneResultDto;
import com.otonomc3.core.operation.dto.OperationDroneResultDto.Outcome;
import com.otonomc3.core.operation.dto.OperationDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

/** Which drone gets which command on each change of an operation. */
@ExtendWith(MockitoExtension.class)
class OperationCommandServiceTest {

	private static final long ID = 7;
	private static final long MISSION = 5;
	private static final Instant JOINED = Instant.parse("2026-12-21T08:00:00Z");
	private static final Instant STARTED = Instant.parse("2026-12-21T09:00:00Z");

	@Mock
	private OperationService operationService;

	@Mock
	private OperationFollowUpService followUps;

	@Mock
	private CommandService commandService;

	@Mock
	private CommandRepository commandRepository;

	@Mock
	private MissionLaunchService launchService;

	@Mock
	private DroneMissionService droneMissions;

	@Mock
	private DroneLiveStateService liveStateService;

	@Mock
	private ApplicationEventPublisher eventPublisher;

	@Mock
	private PreflightCheck preflight;

	private OperationCommandService service;

	@BeforeEach
	void setUp() {
		service = new OperationCommandService(operationService, followUps, commandService, commandRepository,
				launchService, droneMissions, liveStateService, new FlightPhaseResolver(),
				new DroneReturnCheck(commandRepository), eventPublisher, preflight);
		lenient().when(commandService.issue(anyInt(), any(), any(), anyString())).thenAnswer(
				call -> command(call.getArgument(0), call.getArgument(1), CommandStatus.PENDING));
	}

	@Test
	void everyResultIsPublishedAndTheCommandsAreMarkedAsTheOperations() {
		transition(OperationAction.ABORT, OperationStatus.ABORTED, member(1, MISSION), member(2, MISSION));
		state(1, airborne("AUTO"));
		state(2, onGround());
		when(commandService.issue(eq(1), any(), any(), anyString())).thenAnswer(call -> {
			assertThat(OperationCommandScope.current()).contains(ID);
			return command(1, call.getArgument(1), CommandStatus.PENDING);
		});

		List<OperationDroneResultDto> results = service.abort(ID).results();

		assertThat(results.getFirst().outcome()).isEqualTo(Outcome.SENT);
		results.forEach(result -> verify(eventPublisher).publishEvent(new OperationDroneResultEvent(ID, result)));
		assertThat(OperationCommandScope.current()).isEmpty();
	}

	// --- start ------------------------------------------------------------------------

	@Test
	void startLaunchesTheMissionsAfterTheChangeIsStored() {
		transition(OperationAction.START, OperationStatus.ACTIVE, member(1, MISSION), member(2, null), member(3, 6L));
		MissionLaunchDto first = launch(1, MISSION, MissionLaunchStatus.TAKING_OFF, 100.0, null);
		launch(3, 6, MissionLaunchStatus.UPLOADING, null, null);

		OperationChangeDto change = service.start(ID);

		assertThat(change.operation().status()).isEqualTo(OperationStatus.ACTIVE);
		assertThat(change.results()).extracting(OperationDroneResultDto::outcome)
				.containsExactly(Outcome.SENT, Outcome.SKIPPED, Outcome.SENT);
		assertThat(change.results()).extracting(OperationDroneResultDto::command)
				.containsExactly(CommandType.TAKEOFF, null, CommandType.MISSION_UPLOAD);
		assertThat(change.results().getFirst().commandId()).isEqualTo(first.commandId());
		assertThat(change.results().get(1).reason()).isEqualTo("Operasyonda görevi yok");
		InOrder order = inOrder(operationService, launchService);
		order.verify(operationService).transition(ID, OperationAction.START);
		order.verify(launchService).launch(MISSION, 1);
		order.verify(launchService).launch(6, 3);
		verify(launchService, never()).launch(anyLong(), eq(2));
	}

	@Test
	void aRefusedLaunchDoesNotStopTheOthers() {
		transition(OperationAction.START, OperationStatus.ACTIVE, member(1, MISSION), member(2, MISSION),
				member(3, MISSION), member(4, MISSION));
		when(launchService.launch(MISSION, 1)).thenThrow(new DroneNotOnlineException(1, LinkStatus.LOST));
		when(launchService.launch(MISSION, 2)).thenThrow(new DroneNotFoundException(2));
		launch(3, MISSION, MissionLaunchStatus.FAILED, 100.0, "Kalkış gönderilemedi");
		launch(4, MISSION, MissionLaunchStatus.TAKING_OFF, 100.0, null);

		List<OperationDroneResultDto> results = service.start(ID).results();

		assertThat(results).extracting(OperationDroneResultDto::outcome).containsExactly(Outcome.REJECTED,
				Outcome.REJECTED, Outcome.REJECTED, Outcome.SENT);
		assertThat(results.get(0).reason()).contains("komut ulaşmaz");
		assertThat(results.get(1).reason()).isEqualTo("İHA'dan hiç veri alınmadı");
		assertThat(results.get(2).reason()).isEqualTo("Kalkış gönderilemedi");
	}

	@Test
	void aRefusedTransitionSendsNothing() {
		when(operationService.transition(ID, OperationAction.PAUSE))
				.thenThrow(OperationStateException.transition(ID, OperationStatus.PLANNED, OperationAction.PAUSE));

		assertThatThrownBy(() -> service.pause(ID)).isInstanceOf(OperationStateException.class);

		verifyNoInteractions(launchService, commandService, followUps);
	}

	// --- pause and abort --------------------------------------------------------------

	@Test
	void pauseHoldsOnlyTheDronesInTheAir() {
		transition(OperationAction.PAUSE, OperationStatus.PAUSED, member(1, MISSION), member(2, MISSION), member(3, null));
		state(1, airborne("AUTO"));
		state(2, onGround());
		state(3, airborne("GUIDED"));

		List<OperationDroneResultDto> results = service.pause(ID).results();

		assertThat(results).extracting(OperationDroneResultDto::outcome)
				.containsExactly(Outcome.SENT, Outcome.SKIPPED, Outcome.SENT);
		assertThat(results.get(1).reason()).isEqualTo("İHA yerde");
		verify(commandService).issue(1, CommandType.LOITER, null, "Operasyon duraklatıldı: Şafak");
		verify(commandService).issue(3, CommandType.LOITER, null, "Operasyon duraklatıldı: Şafak");
		verify(commandService, never()).issue(eq(2), any(), any(), any());
		InOrder order = inOrder(launchService, commandService);
		order.verify(launchService).cancel(1, "Operasyon duraklatıldı");
		order.verify(commandService).issue(eq(1), any(), any(), any());
		order.verify(launchService).cancel(2, "Operasyon duraklatıldı");
	}

	@Test
	void abortSendsTheDronesInTheAirHome() {
		transition(OperationAction.ABORT, OperationStatus.ABORTED, member(1, MISSION), member(2, MISSION));
		state(1, airborne("LOITER"));
		state(2, onGround());

		List<OperationDroneResultDto> results = service.abort(ID).results();

		assertThat(results).extracting(OperationDroneResultDto::outcome).containsExactly(Outcome.SENT, Outcome.SKIPPED);
		verify(launchService).cancel(1, "Operasyon iptal edildi");
		verify(launchService).cancel(2, "Operasyon iptal edildi");
		verify(commandService).issue(1, CommandType.RTL, null, "Operasyon iptal edildi: Şafak");
		verify(commandService, never()).issue(eq(2), any(), any(), any());
	}

	/** Holding a drone that returns (e.g. for its battery) or lands would undo that. */
	@ParameterizedTest
	@EnumSource(value = OperationAction.class, names = { "PAUSE", "RESUME", "ABORT" })
	void returningAndLandingDronesAreLeftAlone(OperationAction action) {
		transition(action, action == OperationAction.RESUME ? OperationStatus.ACTIVE : OperationStatus.PAUSED,
				member(1, MISSION), member(2, MISSION), member(3, MISSION), member(4, MISSION));
		state(1, airborne("RTL"));
		state(2, airborne("AUTO"));
		newestCommand(2, CommandType.RTL, CommandStatus.PENDING);
		state(3, airborne("AUTO"));
		newestCommand(3, CommandType.LAND, CommandStatus.ACCEPTED);
		state(4, airborne("QLAND"));

		List<OperationDroneResultDto> results = change(action).results();

		assertThat(results).extracting(OperationDroneResultDto::outcome).containsOnly(Outcome.SKIPPED);
		assertThat(results).extracting(OperationDroneResultDto::reason).containsExactly("İHA eve dönüyor",
				"İHA eve dönüyor", "İHA eve dönüyor", "İHA iniş yapıyor");
		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(launchService, never()).launch(anyLong(), anyInt());
	}

	@Test
	void aRefusedReturnDoesNotCountAsReturning() {
		transition(OperationAction.PAUSE, OperationStatus.PAUSED, member(1, MISSION));
		state(1, airborne("AUTO"));
		newestCommand(1, CommandType.RTL, CommandStatus.REJECTED);

		assertThat(service.pause(ID).results().getFirst().outcome()).isEqualTo(Outcome.SENT);
	}

	@Test
	void aRefusedCommandDoesNotStopTheOthers() {
		transition(OperationAction.PAUSE, OperationStatus.PAUSED, member(1, MISSION), member(2, MISSION),
				member(3, MISSION), member(4, MISSION));
		state(1, drone().mode("TAKEOFF").armed(true).altRel(50.0));
		cancelled(1, MissionLaunchStatus.TAKING_OFF);
		when(commandService.issue(eq(1), eq(CommandType.LOITER), isNull(), anyString())).thenThrow(
				new CommandNotAllowedException(1, CommandType.LOITER, FlightPhase.TAKING_OFF, CommandRules.TAKING_OFF));
		// Offline: its last telemetry says "on the ground", which is not trusted.
		when(liveStateService.find(2)).thenReturn(Optional.of(onGround().state(LinkStatus.LOST)));
		when(commandService.issue(eq(2), eq(CommandType.LOITER), isNull(), anyString()))
				.thenThrow(new DroneNotOnlineException(2, LinkStatus.LOST));
		state(3, airborne("AUTO"));
		when(commandService.issue(eq(3), eq(CommandType.LOITER), isNull(), anyString()))
				.thenReturn(command(3, CommandType.LOITER, CommandStatus.FAILED));
		state(4, airborne("AUTO"));

		List<OperationDroneResultDto> results = service.pause(ID).results();

		assertThat(results).extracting(OperationDroneResultDto::outcome).containsExactly(Outcome.REJECTED,
				Outcome.REJECTED, Outcome.REJECTED, Outcome.SENT);
		assertThat(results.get(0).reason()).isEqualTo(CommandRules.TAKING_OFF);
		assertThat(results.get(0).launchCancelled()).isTrue();
		assertThat(results.get(1).reason()).contains("komut ulaşmaz");
		assertThat(results.get(3).launchCancelled()).isFalse();
	}

	// --- cancelled launches with a command already sent -------------------------------

	@Test
	void pauseDuringAnUploadHoldsTheDroneAfterwards() {
		transition(OperationAction.PAUSE, OperationStatus.PAUSED, member(1, MISSION));
		UUID upload = cancelled(1, MissionLaunchStatus.UPLOADING);

		OperationDroneResultDto result = service.pause(ID).results().getFirst();

		assertThat(result.outcome()).isEqualTo(Outcome.DEFERRED);
		assertThat(result.launchCancelled()).isTrue();
		verify(followUps).add(1, ID, OperationStatus.PAUSED, CommandType.LOITER, upload, upload,
				"Operasyon duraklatıldı: Şafak");
		verify(commandService, never()).issue(anyInt(), any(), any(), any());
	}

	@Test
	void abortDuringAnUploadSendsRtlNowAndFollowsItUp() {
		transition(OperationAction.ABORT, OperationStatus.ABORTED, member(1, MISSION));
		UUID upload = cancelled(1, MissionLaunchStatus.UPLOADING);

		OperationDroneResultDto result = service.abort(ID).results().getFirst();

		assertThat(result.outcome()).isEqualTo(Outcome.SENT);
		verify(followUps).add(1, ID, OperationStatus.ABORTED, CommandType.RTL, upload, result.commandId(),
				"Operasyon iptal edildi: Şafak");
	}

	@Test
	void abortBeforeLiftOffBringsTheDroneHomeOnceItFlies() {
		transition(OperationAction.ABORT, OperationStatus.ABORTED, member(1, MISSION));
		state(1, onGround());
		UUID takeoff = cancelled(1, MissionLaunchStatus.TAKING_OFF);

		assertThat(service.abort(ID).results().getFirst().outcome()).isEqualTo(Outcome.DEFERRED);

		verify(followUps).add(1, ID, OperationStatus.ABORTED, CommandType.RTL, takeoff, takeoff,
				"Operasyon iptal edildi: Şafak");
		verify(commandService, never()).issue(anyInt(), any(), any(), any());
	}

	// --- resume -----------------------------------------------------------------------

	@Test
	void resumeContinuesStartedMissionsAndLaunchesTheOthers() {
		transition(OperationAction.RESUME, OperationStatus.ACTIVE, member(1, MISSION), member(2, MISSION),
				member(3, MISSION), member(4, null), member(5, MISSION), member(6, MISSION));
		state(1, airborne("LOITER"));
		assigned(1, MISSION, STARTED.plusSeconds(60));
		// On the ground, never launched.
		state(2, onGround());
		launch(2, MISSION, MissionLaunchStatus.TAKING_OFF, 100.0, null);
		// Landed after it had flown.
		state(3, onGround());
		lenient().when(commandRepository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(eq(3), any(), eq(STARTED)))
				.thenReturn(true);
		// Flies another mission, or the same one from before the operation.
		state(5, airborne("LOITER"));
		assigned(5, 99, STARTED.plusSeconds(60));
		launch(5, MISSION, MissionLaunchStatus.UPLOADING, null, null);
		state(6, airborne("LOITER"));
		assigned(6, MISSION, STARTED.minusSeconds(60));
		launch(6, MISSION, MissionLaunchStatus.UPLOADING, null, null);

		List<OperationDroneResultDto> results = service.resume(ID).results();

		assertThat(results).extracting(OperationDroneResultDto::command).containsExactly(CommandType.RESUME_MISSION,
				CommandType.TAKEOFF, null, null, CommandType.MISSION_UPLOAD, CommandType.MISSION_UPLOAD);
		assertThat(results.get(2).reason()).isEqualTo("İHA yerde");
		assertThat(results.get(3).reason()).isEqualTo("Operasyonda görevi yok");
		verify(commandService).issue(1, CommandType.RESUME_MISSION, null, "Operasyon devam ettirildi: Şafak");
		verify(launchService, never()).launch(anyLong(), eq(1));
		verify(commandService, never()).issue(eq(4), any(), any(), any());
		verify(launchService, never()).cancel(anyInt(), anyString());
	}

	/** Its launch was cancelled during the takeoff, so it circles in mode TAKEOFF without a mission. */
	@Test
	void resumeUploadsTheMissionOfACancelledTakeoff() {
		transition(OperationAction.RESUME, OperationStatus.ACTIVE, member(1, MISSION));
		state(1, drone().mode("TAKEOFF").armed(true).altRel(100.0));
		launch(1, MISSION, MissionLaunchStatus.UPLOADING, null, null);

		assertThat(service.resume(ID).results().getFirst().command()).isEqualTo(CommandType.MISSION_UPLOAD);
	}

	// --- complete ---------------------------------------------------------------------

	@Test
	void completeSendsNothingByDefault() {
		transition(OperationAction.COMPLETE, OperationStatus.COMPLETED, member(1, MISSION));

		assertThat(service.complete(ID, false).results().getFirst().outcome()).isEqualTo(Outcome.SKIPPED);

		verifyNoInteractions(commandService, launchService);
	}

	@Test
	void completeWithReturnHomeSendsRtl() {
		transition(OperationAction.COMPLETE, OperationStatus.COMPLETED, member(1, MISSION), member(2, MISSION));
		state(1, airborne("AUTO"));
		state(2, onGround());

		assertThat(service.complete(ID, true).results()).extracting(OperationDroneResultDto::outcome)
				.containsExactly(Outcome.SENT, Outcome.SKIPPED);

		verify(commandService).issue(eq(1), eq(CommandType.RTL), isNull(), anyString());
		// Else a running launch would send the mission after the RTL.
		verify(launchService).cancel(eq(1), anyString());
	}

	// --- drones -----------------------------------------------------------------------

	@Test
	void aDroneAddedToAnActiveOperationIsLaunched() {
		OperationDroneRequestDto request = new OperationDroneRequestDto(2, MISSION);
		when(operationService.addDrone(ID, request))
				.thenReturn(operation(OperationStatus.ACTIVE, member(1, MISSION), member(2, MISSION)));
		launch(2, MISSION, MissionLaunchStatus.TAKING_OFF, 100.0, null);

		assertThat(service.addDrone(ID, request).results()).singleElement().satisfies(result -> {
			assertThat(result.droneId()).isEqualTo(2);
			assertThat(result.outcome()).isEqualTo(Outcome.SENT);
		});
		verify(launchService, never()).launch(anyLong(), eq(1));
	}

	@ParameterizedTest
	@EnumSource(value = OperationStatus.class, names = { "PLANNED", "PAUSED" })
	void aDroneAddedToAnotherOperationGetsNothing(OperationStatus status) {
		OperationDroneRequestDto request = new OperationDroneRequestDto(2, MISSION);
		when(operationService.addDrone(ID, request)).thenReturn(operation(status, member(2, MISSION)));

		assertThat(service.addDrone(ID, request).results()).singleElement()
				.extracting(OperationDroneResultDto::outcome).isEqualTo(Outcome.SKIPPED);

		verifyNoInteractions(launchService, commandService);
	}

	@Test
	void aRemovedDroneGetsNoCommandAndItsLaunchStops() {
		when(operationService.removeDrone(ID, 1)).thenReturn(operation(OperationStatus.ACTIVE));

		service.removeDrone(ID, 1);

		verify(launchService).cancel(1, "İHA operasyondan çıkarıldı");
		verify(followUps).forget(1);
		verifyNoInteractions(commandService);
	}

	// --- helpers ----------------------------------------------------------------------

	private OperationChangeDto change(OperationAction action) {
		return switch (action) {
			case START -> service.start(ID);
			case PAUSE -> service.pause(ID);
			case RESUME -> service.resume(ID);
			case COMPLETE -> service.complete(ID, true);
			case ABORT -> service.abort(ID);
			case SUBMIT, APPROVE, REJECT -> throw new IllegalArgumentException(action + " sends no command");
		};
	}

	private void transition(OperationAction action, OperationStatus to, OperationDroneDto... members) {
		when(operationService.transition(ID, action)).thenReturn(operation(to, members));
	}

	private static OperationDto operation(OperationStatus status, OperationDroneDto... members) {
		return new OperationDto(ID, "Şafak", null, status, STARTED, null, JOINED, STARTED, List.of(members), null, null);
	}

	private static OperationDroneDto member(int droneId, Long missionId) {
		return new OperationDroneDto(droneId, missionId, JOINED);
	}

	private void state(int droneId, Telemetry telemetry) {
		when(liveStateService.find(droneId)).thenReturn(Optional.of(telemetry.state()));
	}

	private static Telemetry airborne(String mode) {
		return drone().mode(mode).armed(true).altRel(100.0);
	}

	private static Telemetry onGround() {
		return drone().mode("MANUAL").armed(false).altRel(0.0);
	}

	private UUID cancelled(int droneId, MissionLaunchStatus stoppedAt) {
		UUID commandId = UUID.randomUUID();
		when(launchService.cancel(eq(droneId), anyString()))
				.thenReturn(Optional.of(new CancelledLaunch(stoppedAt, commandId)));
		return commandId;
	}

	private MissionLaunchDto launch(int droneId, long missionId, MissionLaunchStatus status, Double takeoffAlt,
			String reason) {
		MissionLaunchDto launch = new MissionLaunchDto(droneId, missionId, "Görev", status, reason, takeoffAlt,
				UUID.randomUUID(), STARTED, STARTED);
		when(launchService.launch(missionId, droneId)).thenReturn(launch);
		return launch;
	}

	private void assigned(int droneId, long missionId, Instant at) {
		DroneMissionEntity assignment = new DroneMissionEntity();
		assignment.setDroneId(droneId);
		assignment.setMissionId(missionId);
		assignment.setAssignedAt(at);
		when(droneMissions.find(droneId)).thenReturn(Optional.of(assignment));
	}

	private void newestCommand(int droneId, CommandType type, CommandStatus status) {
		CommandEntity command = new CommandEntity();
		command.setId(UUID.randomUUID());
		command.setType(type);
		command.setStatus(status);
		when(commandRepository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(eq(droneId), any()))
				.thenReturn(Optional.of(command));
	}

	private static CommandDto command(int droneId, CommandType type, CommandStatus status) {
		return new CommandDto(UUID.randomUUID(), droneId, type, Map.of(), status, null, STARTED, null, null);
	}

}
