package com.otonomc3.core.drone.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.bingo.dto.ReturnBatteryDto;
import com.otonomc3.core.bingo.service.ReturnEstimate;
import com.otonomc3.core.command.dto.CommandAvailabilityDto;
import com.otonomc3.core.command.service.CommandRules;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.dto.DroneStateResponseDto;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.mission.service.MissionProgress;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.Test;

/** DroneMapper gives exactly what DroneStateResponseDto.from gave before the move to MapStruct. */
class DroneMapperTest {

	private static final Instant T0 = Instant.parse("2026-11-08T12:00:00Z");

	private final DroneMapper mapper = new DroneMapperImpl();

	@Test
	void fullStateWithMissionEqualsTheOldConversion() {
		DroneLiveState state = state(fullMessage());
		MissionProgress progress = new MissionProgress(0.37, 2, 12.5, MissionProgress.Phase.APPROACH, 2400.0);
		Map<CommandType, CommandAvailabilityDto> available = CommandRules.availability(FlightPhase.AIRBORNE,
				LinkStatus.ONLINE, state.message(), false);
		DroneStateResponseDto.View view = new DroneStateResponseDto.View(FlightPhase.AIRBORNE, available,
				"Görevde · Şafak Operasyonu", CommandType.LOITER, "Şafak Operasyonu", true,
				new ReturnBatteryDto(18, ReturnEstimate.Level.WARNING, 4200, 6.5, true, false));

		DroneStateResponseDto dto = mapper.toDto(state, progress, view);

		assertThat(dto).isEqualTo(legacyFrom(state, progress, view));
		assertThat(dto.ageMs()).isEqualTo(1500);
		assertThat(dto.returnBattery().requiredPercent()).isEqualTo(18);
		// Passed on as it is, not copied.
		assertThat(dto.availableCommands()).isSameAs(available);
	}

	@Test
	void stateWithoutMissionOrOptionalTelemetryEqualsTheOldConversion() {
		TelemetryMessageDto message = new TelemetryMessageDto(TelemetryMessageDto.SCHEMA_VERSION,
				UUID.fromString("0f4c2b1e-6a7d-4e1f-8a2b-3c4d5e6f7a8b"), 1, 7L, T0,
				null, null, null, null, null, null, null, null, null);
		DroneLiveState state = state(message);
		DroneStateResponseDto.View view = new DroneStateResponseDto.View(FlightPhase.UNKNOWN, Map.of(),
				"Durum bilinmiyor", null, null, false);

		DroneStateResponseDto dto = mapper.toDto(state, null, view);

		assertThat(dto).isEqualTo(legacyFrom(state, null, view));
		assertThat(dto.missionProgress()).isNull();
		assertThat(dto.missionPhase()).isNull();
	}

	private static DroneLiveState state(TelemetryMessageDto message) {
		return new DroneLiveState(message, T0.plusMillis(200), Duration.ofMillis(1500), LinkStatus.ONLINE);
	}

	private static TelemetryMessageDto fullMessage() {
		return new TelemetryMessageDto(TelemetryMessageDto.SCHEMA_VERSION,
				UUID.fromString("0f4c2b1e-6a7d-4e1f-8a2b-3c4d5e6f7a8b"), 3, 42L, T0,
				new TelemetryMessageDto.Position(38.61, 39.28, 1210.0, 120.0, 90.0),
				new TelemetryMessageDto.Velocity(22.0, 23.5, 0.4),
				new TelemetryMessageDto.Battery(64, 15.8),
				new TelemetryMessageDto.Gps(3, 14),
				new TelemetryMessageDto.Status("AUTO", true, false, 0, 4),
				new TelemetryMessageDto.Home(38.60, 39.27, 1090.0),
				new TelemetryMessageDto.Attitude(4.5, -1.2),
				new TelemetryMessageDto.Terrain(1095.0, 115.0, "OK"),
				new TelemetryMessageDto.Navigation(3.2, 410.0));
	}

	/** The body of the removed DroneStateResponseDto.from(state, progress, view), kept as the reference. */
	private static DroneStateResponseDto legacyFrom(DroneLiveState state, MissionProgress progress,
			DroneStateResponseDto.View view) {
		TelemetryMessageDto message = state.message();
		return new DroneStateResponseDto(
				message.droneId(),
				state.linkStatus(),
				state.lastSeenAt(),
				state.age().toMillis(),
				message.sessionId(),
				message.seq(),
				message.timestamp(),
				message.position(),
				message.velocity(),
				message.battery(),
				message.gps(),
				message.status(),
				message.home(),
				message.attitude(),
				progress == null ? null : progress.fraction(),
				progress == null ? null : progress.lap(),
				message.terrain(),
				message.navigation(),
				progress == null ? null : progress.deviationM(),
				progress == null ? null : progress.phase(),
				progress == null ? null : progress.toFirstM(),
				view.flightPhase(),
				view.availableCommands(),
				view.statusText(),
				view.primaryCommand(),
				view.missionName(),
				view.missionOutdated(),
				view.returnBattery());
	}

}
