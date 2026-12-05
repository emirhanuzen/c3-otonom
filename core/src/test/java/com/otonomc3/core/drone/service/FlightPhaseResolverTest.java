package com.otonomc3.core.drone.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.service.CommandCompletedEvent;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.Test;

class FlightPhaseResolverTest {

	private final FlightPhaseResolver resolver = new FlightPhaseResolver();

	@Test
	void disarmedIsGroundSafeWhateverTheAltitude() {
		assertThat(phase(drone().armed(false).altRel(0.0))).isEqualTo(FlightPhase.GROUND_SAFE);
		// A stale altitude does not make a disarmed drone fly.
		assertThat(phase(drone().armed(false).altRel(120.0).groundSpeed(20.0))).isEqualTo(FlightPhase.GROUND_SAFE);
	}

	@Test
	void armedOnTheRunwayIsGroundArmed() {
		assertThat(phase(drone().mode("MANUAL").armed(true).altRel(0.4).groundSpeed(0.0)))
				.isEqualTo(FlightPhase.GROUND_ARMED);
		// Rolling, but slower than 8 m/s and below 10 m.
		assertThat(phase(drone().mode("MANUAL").armed(true).altRel(2.0).groundSpeed(7.9).airSpeed(9.9)))
				.isEqualTo(FlightPhase.GROUND_ARMED);
	}

	@Test
	void tenMetresAboveHomeIsAirborne() {
		assertThat(phase(drone().armed(true).altRel(9.9))).isEqualTo(FlightPhase.GROUND_ARMED);
		assertThat(phase(drone().armed(true).altRel(10.0))).isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void overAValleyBelowHomeIsAirborneByTheHeightAboveTheGround() {
		// 60 m below the takeoff point, 250 m above the valley floor, flying slowly into the wind.
		TelemetryMessageDto valley = drone().armed(true).altRel(-60.0).agl(250.0).groundSpeed(4.0).message();

		assertThat(resolver.resolve(valley)).isEqualTo(FlightPhase.AIRBORNE);
		assertThat(FlightPhaseResolver.isAirborne(valley)).isTrue();
	}

	@Test
	void overAValleyWithoutTerrainDataTheSpeedStillTells() {
		assertThat(phase(drone().armed(true).altRel(-60.0).groundSpeed(22.0))).isEqualTo(FlightPhase.AIRBORNE);
		assertThat(phase(drone().armed(true).altRel(-60.0).airSpeed(18.0))).isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void aglIsOnlyUsedWithTerrainDataOk() {
		// Terrain data still loading: agl is not trusted, the height above home is used.
		assertThat(phase(drone().armed(true).altRel(3.0).terrainStatus("PENDING"))).isEqualTo(FlightPhase.GROUND_ARMED);
		// On a hill above home: altRel is high, but the ground is right below.
		assertThat(phase(drone().armed(true).altRel(80.0).agl(0.5).groundSpeed(0.0)))
				.isEqualTo(FlightPhase.GROUND_ARMED);
	}

	@Test
	void groundSpeedOrAirspeedAloneMakesItAirborne() {
		assertThat(phase(drone().armed(true).altRel(1.0).groundSpeed(8.0))).isEqualTo(FlightPhase.AIRBORNE);
		assertThat(phase(drone().armed(true).altRel(1.0).airSpeed(10.0))).isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void takeoffModeIsTakingOff() {
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(0.0))).isEqualTo(FlightPhase.TAKING_OFF);
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(45.0).groundSpeed(20.0)))
				.isEqualTo(FlightPhase.TAKING_OFF);
		// Disarmed in TAKEOFF mode (refused arm): still on the ground.
		assertThat(phase(drone().mode("TAKEOFF").armed(false).altRel(0.0))).isEqualTo(FlightPhase.GROUND_SAFE);
	}

	@Test
	void landingModeIsLanding() {
		assertThat(phase(drone().mode("QLAND").armed(true).altRel(30.0))).isEqualTo(FlightPhase.LANDING);
		assertThat(phase(drone().mode("LAND").armed(true).altRel(30.0))).isEqualTo(FlightPhase.LANDING);
	}

	@Test
	void anAcceptedLandIsLandingInAutoUntilAnotherFlightCommandOrDisarm() {
		Telemetry approach = drone().mode("AUTO").armed(true).altRel(60.0).groundSpeed(20.0);
		assertThat(phase(approach)).isEqualTo(FlightPhase.AIRBORNE);

		resolver.onCommandCompleted(event(CommandType.LAND, CommandStatus.PENDING));
		assertThat(phase(approach)).isEqualTo(FlightPhase.AIRBORNE);     // not accepted yet

		resolver.onCommandCompleted(event(CommandType.LAND, CommandStatus.ACCEPTED));
		assertThat(phase(approach)).isEqualTo(FlightPhase.LANDING);
		// The landing flies in AUTO; RTL mode (e.g. the battery failsafe) is not a landing.
		assertThat(phase(drone().mode("RTL").armed(true).altRel(60.0))).isEqualTo(FlightPhase.AIRBORNE);
		// Rolling out after touchdown, still armed.
		assertThat(phase(drone().mode("AUTO").armed(true).altRel(0.0).groundSpeed(12.0))).isEqualTo(FlightPhase.LANDING);

		resolver.onCommandCompleted(event(CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED));
		assertThat(phase(approach)).isEqualTo(FlightPhase.AIRBORNE);      // a new mission ends it
	}

	@Test
	void disarmingEndsTheLanding() {
		resolver.onCommandCompleted(event(CommandType.LAND, CommandStatus.ACCEPTED));
		assertThat(phase(drone().armed(false).altRel(0.0))).isEqualTo(FlightPhase.GROUND_SAFE);

		// Armed again for the next flight: not a landing any more.
		assertThat(phase(drone().mode("AUTO").armed(true).altRel(50.0))).isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void unknownArmedStateOrNoHeightAndSpeedIsUnknown() {
		assertThat(phase(drone().mode(null).altRel(100.0))).isEqualTo(FlightPhase.UNKNOWN);
		assertThat(phase(drone().armed(true))).isEqualTo(FlightPhase.UNKNOWN);
		assertThat(resolver.resolve((DroneLiveState) null)).isEqualTo(FlightPhase.UNKNOWN);
	}

	private FlightPhase phase(Telemetry telemetry) {
		return resolver.resolve(telemetry.state());
	}

	private static CommandCompletedEvent event(CommandType type, CommandStatus status) {
		return new CommandCompletedEvent(new CommandDto(UUID.randomUUID(), 1, type, Map.of(), status, null,
				Telemetry.T0, Instant.EPOCH, null, null));
	}

}
