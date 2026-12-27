package com.otonomc3.core.operation.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.command.service.DroneNotOnlineException;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.drone.service.Telemetry;
import com.otonomc3.core.operation.persistence.OperationDroneRepository;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationRepository;
import com.otonomc3.core.security.CurrentUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class OperationFollowUpServiceTest {

	private static final long ID = 7;
	private static final int DRONE = 1;
	private static final Instant T0 = Instant.parse("2026-12-21T09:00:00Z");
	private static final UUID LAUNCH_COMMAND = UUID.randomUUID();

	@Mock
	private OperationRepository operations;

	@Mock
	private OperationDroneRepository members;

	@Mock
	private CommandService commandService;

	@Mock
	private CommandRepository commandRepository;

	@Mock
	private DroneLiveStateService liveStateService;

	@Mock
	private Clock clock;

	private OperationFollowUpService service;

	/** The operation the last command was issued for. */
	private Optional<Long> scope = Optional.empty();
	private String sentBy;

	@BeforeEach
	void setUp() {
		service = new OperationFollowUpService(operations, members, commandService, liveStateService,
				new FlightPhaseResolver(), new DroneReturnCheck(commandRepository), clock);
		lenient().when(clock.instant()).thenReturn(T0);
		lenient().when(members.existsById(any())).thenReturn(true);
		lenient().when(commandService.issue(anyInt(), any(), any(), any())).thenAnswer(
				call -> {
					scope = OperationCommandScope.current();
					sentBy = CurrentUser.name();
					return dto(UUID.randomUUID(), call.getArgument(1), CommandStatus.PENDING);
				});
	}

	@Test
	void loiterWaitsForTheUploadAndForModeAuto() {
		pausedDuringUpload();
		upload(CommandStatus.PENDING);
		telemetry(takingOff());
		service.tick();
		verifySent(CommandType.LOITER, 0);

		// The upload is done, but the telemetry still shows TAKEOFF, where a LOITER is refused.
		upload(CommandStatus.ACCEPTED);
		service.tick();
		verifySent(CommandType.LOITER, 0);

		telemetry(airborne("AUTO"));
		service.tick();
		service.tick();
		verifySent(CommandType.LOITER, 1);
		assertThat(scope).contains(ID);
	}

	@Test
	void theLaterCommandHasTheNameOfWhoPaused() {
		CurrentUser.callAs("ayse", () -> {
			pausedDuringUpload();
			return null;
		});
		upload(CommandStatus.ACCEPTED);
		telemetry(airborne("AUTO"));

		service.tick();

		verifySent(CommandType.LOITER, 1);
		assertThat(sentBy).isEqualTo("ayse");
		assertThat(CurrentUser.name()).isNull();
	}

	@Test
	void aTimedOutUploadMayStillBeFlownSoTheDroneIsHeld() {
		pausedDuringUpload();
		upload(CommandStatus.TIMEOUT);
		telemetry(airborne("AUTO"));

		service.tick();

		verifySent(CommandType.LOITER, 1);
	}

	@ParameterizedTest
	@EnumSource(value = CommandStatus.class, names = { "REJECTED", "FAILED", "EXPIRED" })
	void afterAnUploadThatDidNotSucceedNothingIsSent(CommandStatus status) {
		pausedDuringUpload();
		upload(status);
		telemetry(airborne("AUTO"));

		service.tick();
		upload(CommandStatus.ACCEPTED);
		service.tick();

		verifySent(CommandType.LOITER, 0);
	}

	@Test
	void nothingIsSentOnceTheOperationGoesOn() {
		pausedDuringUpload();
		operation(OperationStatus.ACTIVE);
		service.tick();
		operation(OperationStatus.PAUSED);
		upload(CommandStatus.ACCEPTED);
		telemetry(airborne("AUTO"));
		service.tick();

		verifySent(CommandType.LOITER, 0);
	}

	@Test
	void nothingIsSentToARemovedDrone() {
		pausedDuringUpload();
		when(members.existsById(any())).thenReturn(false);

		service.tick();

		verifySent(CommandType.LOITER, 0);
	}

	@Test
	void nothingIsSentAfterAnOperatorTookOver() {
		pausedDuringUpload();
		newest(UUID.randomUUID(), CommandType.GOTO, CommandStatus.ACCEPTED);

		service.tick();

		verifySent(CommandType.LOITER, 0);
	}

	@Test
	void aReturningDroneIsLeftAlone() {
		pausedDuringUpload();
		upload(CommandStatus.ACCEPTED);
		telemetry(airborne("RTL"));

		service.tick();
		telemetry(airborne("AUTO"));
		service.tick();

		verifySent(CommandType.LOITER, 0);
	}

	@Test
	void forgottenAndTooOldFollowUpsAreNotSent() {
		pausedDuringUpload();
		service.forget(DRONE);
		service.tick();
		verifySent(CommandType.LOITER, 0);

		pausedDuringUpload();
		upload(CommandStatus.ACCEPTED);
		telemetry(airborne("AUTO"));
		when(clock.instant()).thenReturn(T0.plus(OperationFollowUpService.MAX_AGE).plusSeconds(1));
		service.tick();
		verifySent(CommandType.LOITER, 0);
	}

	@Test
	void aFailedAttemptIsRepeated() {
		pausedDuringUpload();
		upload(CommandStatus.ACCEPTED);
		telemetry(airborne("AUTO"));
		when(commandService.issue(eq(DRONE), eq(CommandType.LOITER), any(), any()))
				.thenThrow(new DroneNotOnlineException(DRONE, LinkStatus.STALE))
				.thenReturn(dto(UUID.randomUUID(), CommandType.LOITER, CommandStatus.PENDING));

		service.tick();
		service.tick();
		service.tick();

		verifySent(CommandType.LOITER, 2);
	}

	@Test
	void abortedTakeoffComesHomeOnceItFlies() {
		operation(OperationStatus.ABORTED);
		service.add(DRONE, ID, OperationStatus.ABORTED, CommandType.RTL, LAUNCH_COMMAND, LAUNCH_COMMAND, "not");
		launchCommand(CommandType.TAKEOFF, CommandStatus.ACCEPTED);
		telemetry(drone().mode("TAKEOFF").armed(false).altRel(0.0));
		service.tick();
		verifySent(CommandType.RTL, 0);

		telemetry(takingOff());
		service.tick();
		verifySent(CommandType.RTL, 1);
	}

	/** The RTL sent right after the upload waited too long at the adapter: the mission would be flown. */
	@Test
	void anExpiredRtlIsSentAgain() {
		operation(OperationStatus.ABORTED);
		UUID rtl = UUID.randomUUID();
		service.add(DRONE, ID, OperationStatus.ABORTED, CommandType.RTL, LAUNCH_COMMAND, rtl, "not");
		when(commandService.find(LAUNCH_COMMAND))
				.thenReturn(dto(LAUNCH_COMMAND, CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED));
		telemetry(airborne("AUTO"));
		newest(rtl, CommandType.RTL, CommandStatus.PENDING);
		service.tick();
		verifySent(CommandType.RTL, 0);

		newest(rtl, CommandType.RTL, CommandStatus.EXPIRED);
		service.tick();
		service.tick();
		verifySent(CommandType.RTL, 1);
	}

	@Test
	void anAcceptedRtlNeedsNoFollowUp() {
		operation(OperationStatus.ABORTED);
		UUID rtl = UUID.randomUUID();
		service.add(DRONE, ID, OperationStatus.ABORTED, CommandType.RTL, LAUNCH_COMMAND, rtl, "not");
		when(commandService.find(LAUNCH_COMMAND))
				.thenReturn(dto(LAUNCH_COMMAND, CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED));
		telemetry(airborne("AUTO"));
		newest(rtl, CommandType.RTL, CommandStatus.ACCEPTED);

		service.tick();

		verifySent(CommandType.RTL, 0);
	}

	// --- helpers ----------------------------------------------------------------------

	private void pausedDuringUpload() {
		operation(OperationStatus.PAUSED);
		service.add(DRONE, ID, OperationStatus.PAUSED, CommandType.LOITER, LAUNCH_COMMAND, LAUNCH_COMMAND, "not");
	}

	private void operation(OperationStatus status) {
		OperationEntity entity = new OperationEntity();
		entity.setId(ID);
		entity.setStatus(status);
		lenient().when(operations.findById(ID)).thenReturn(Optional.of(entity));
	}

	private void upload(CommandStatus status) {
		launchCommand(CommandType.MISSION_UPLOAD, status);
	}

	private void launchCommand(CommandType type, CommandStatus status) {
		lenient().when(commandService.find(LAUNCH_COMMAND)).thenReturn(dto(LAUNCH_COMMAND, type, status));
		newest(LAUNCH_COMMAND, type, status);
	}

	private void newest(UUID id, CommandType type, CommandStatus status) {
		CommandEntity command = new CommandEntity();
		command.setId(id);
		command.setType(type);
		command.setStatus(status);
		lenient().when(commandRepository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(eq(DRONE), any()))
				.thenReturn(Optional.of(command));
	}

	private void telemetry(Telemetry telemetry) {
		lenient().when(liveStateService.find(DRONE)).thenReturn(Optional.of(telemetry.state()));
	}

	private static Telemetry airborne(String mode) {
		return drone().mode(mode).armed(true).altRel(100.0);
	}

	private static Telemetry takingOff() {
		// Still climbing: below the default takeoff altitude (60 m) minus its margin.
		return drone().mode("TAKEOFF").armed(true).altRel(30.0);
	}

	private void verifySent(CommandType type, int times) {
		verify(commandService, times == 0 ? never() : times(times)).issue(eq(DRONE), eq(type), any(), any());
	}

	private static CommandDto dto(UUID id, CommandType type, CommandStatus status) {
		return new CommandDto(id, DRONE, type, Map.of(), status, null, T0, null, null);
	}

}
