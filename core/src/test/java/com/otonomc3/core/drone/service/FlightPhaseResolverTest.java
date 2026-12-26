package com.otonomc3.core.drone.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.mapper.CommandParamsCodec;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandCompletedEvent;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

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
	void circlingInTakeoffModeAtItsAltitudeIsAirborne() {
		// ArduPlane stays in TAKEOFF and circles at the altitude of the last accepted TAKEOFF (here 60 m).
		resolver.onCommandCompleted(event(CommandType.TAKEOFF, CommandStatus.ACCEPTED, Map.of("alt", 60.0)));

		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(54.9).groundSpeed(20.0)))
				.isEqualTo(FlightPhase.TAKING_OFF);
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(55.0).groundSpeed(20.0)))
				.isEqualTo(FlightPhase.AIRBORNE);
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(60.0).groundSpeed(20.0)))
				.isEqualTo(FlightPhase.AIRBORNE);
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(66.0).groundSpeed(20.0)))
				.isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void theTakeoffAltitudeIsThatOfTheLastAcceptedTakeoff() {
		resolver.onCommandCompleted(event(CommandType.TAKEOFF, CommandStatus.ACCEPTED, Map.of("alt", 120)));
		resolver.onCommandCompleted(event(CommandType.TAKEOFF, CommandStatus.REJECTED, Map.of("alt", 30.0)));

		// Still climbing to 120 m: 60 m is not the end of this takeoff.
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(60.0))).isEqualTo(FlightPhase.TAKING_OFF);
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(115.0))).isEqualTo(FlightPhase.AIRBORNE);

		resolver.onCommandCompleted(event(CommandType.TAKEOFF, CommandStatus.ACCEPTED, Map.of("alt", 30.0)));
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(25.0))).isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void anUnknownTakeoffAltitudeFallsBackToTheDefault() {
		// No TAKEOFF seen (core restarted, or a takeoff from another ground station): the default 60 m.
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(54.0))).isEqualTo(FlightPhase.TAKING_OFF);
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(55.0))).isEqualTo(FlightPhase.AIRBORNE);

		// An upload after the takeoff forgets its altitude.
		resolver.onCommandCompleted(event(CommandType.TAKEOFF, CommandStatus.ACCEPTED, Map.of("alt", 200.0)));
		resolver.onCommandCompleted(event(CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED, upload(3, false, false)));
		assertThat(phase(drone().mode("TAKEOFF").armed(true).altRel(55.0))).isEqualTo(FlightPhase.AIRBORNE);

		// Without an altitude above home the takeoff has not reached anything.
		assertThat(phase(drone().mode("TAKEOFF").armed(true).agl(100.0).groundSpeed(20.0)))
				.isEqualTo(FlightPhase.TAKING_OFF);
		assertThat(FlightPhaseResolver.phase(drone().mode("TAKEOFF").armed(true).altRel(58.0).message(), false))
				.isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void afterARestartTheTakeoffAltitudeIsReadBack() {
		CommandRepository commands = mock(CommandRepository.class);
		CommandEntity takeoff = new CommandEntity();
		takeoff.setType(CommandType.TAKEOFF);
		takeoff.setStatus(CommandStatus.ACCEPTED);
		takeoff.setParams("{\"alt\": 150}");
		when(commands.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(eq(1), any()))
				.thenReturn(Optional.of(takeoff));
		FlightPhaseResolver restarted = new FlightPhaseResolver(commands,
				new CommandParamsCodec(JsonMapper.builder().build()));

		assertThat(restarted.resolve(drone().mode("TAKEOFF").armed(true).altRel(60.0).state()))
				.isEqualTo(FlightPhase.TAKING_OFF);
		assertThat(restarted.resolve(drone().mode("TAKEOFF").armed(true).altRel(146.0).state()))
				.isEqualTo(FlightPhase.AIRBORNE);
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

	// --- the landing sequence of ROUTE / MISSION_UPLOAD -------------------------------------

	@Test
	void theLandingSequenceOfAnOpenMissionIsLandingInAuto() {
		// 3 waypoints, open: items 1..3, the landing sequence 4..7.
		resolver.onCommandCompleted(event(CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED, upload(3, false, true)));

		assertThat(phase(flying("AUTO", 3))).isEqualTo(FlightPhase.AIRBORNE);    // still on the mission
		assertThat(phase(flying("AUTO", 4))).isEqualTo(FlightPhase.LANDING);     // DO_LAND_START
		assertThat(phase(flying("AUTO", 7))).isEqualTo(FlightPhase.LANDING);     // NAV_LAND
		// RTL (the low-battery failsafe, or the operator's go-around) is not a landing; RTL stays allowed.
		assertThat(phase(flying("RTL", 5))).isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void aLoopsDoJumpIsNotTheLandingSequence() {
		// 3 waypoints, looped: DO_JUMP at 4, the landing sequence 5..8.
		resolver.onCommandCompleted(event(CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED, upload(3, true, true)));

		assertThat(phase(flying("AUTO", 4))).isEqualTo(FlightPhase.AIRBORNE);
		assertThat(phase(flying("AUTO", 5))).isEqualTo(FlightPhase.LANDING);
	}

	@Test
	void aRouteHasItsLandingSequenceAfterItsTarget() {
		resolver.onCommandCompleted(event(CommandType.ROUTE, CommandStatus.ACCEPTED, upload(2, false, true)));

		assertThat(phase(flying("AUTO", 2))).isEqualTo(FlightPhase.AIRBORNE);
		assertThat(phase(flying("AUTO", 3))).isEqualTo(FlightPhase.LANDING);
	}

	@Test
	void anUploadWithoutLandingSequenceOrATakeoffForgetsIt() {
		resolver.onCommandCompleted(event(CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED, upload(3, false, true)));
		resolver.onCommandCompleted(event(CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED, upload(3, false, false)));
		assertThat(phase(flying("AUTO", 4))).isEqualTo(FlightPhase.AIRBORNE);

		resolver.onCommandCompleted(event(CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED, upload(3, false, true)));
		resolver.onCommandCompleted(event(CommandType.TAKEOFF, CommandStatus.ACCEPTED));    // clears the mission
		assertThat(phase(flying("AUTO", 4))).isEqualTo(FlightPhase.AIRBORNE);
	}

	@Test
	void gotoRtlAndLoiterKeepTheMissionOnBoard() {
		resolver.onCommandCompleted(event(CommandType.MISSION_UPLOAD, CommandStatus.ACCEPTED, upload(3, false, true)));
		resolver.onCommandCompleted(event(CommandType.GOTO, CommandStatus.ACCEPTED));
		resolver.onCommandCompleted(event(CommandType.RTL, CommandStatus.ACCEPTED));
		resolver.onCommandCompleted(event(CommandType.LOITER, CommandStatus.ACCEPTED));

		// The battery failsafe jumps to the landing sequence from there.
		assertThat(phase(flying("AUTO", 5))).isEqualTo(FlightPhase.LANDING);
	}

	@Test
	void afterARestartTheMissionOnBoardIsReadBackOnce() {
		CommandRepository commands = mock(CommandRepository.class);
		CommandEntity route = new CommandEntity();
		route.setType(CommandType.ROUTE);
		route.setStatus(CommandStatus.ACCEPTED);
		route.setParams("{\"waypoints\": [[38.61, 39.28, 120], [38.62, 39.29, 120]], "
				+ "\"landing\": {\"approach\": [38.59, 39.3, 60], \"land\": [38.6, 39.3]}}");
		when(commands.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(eq(1), any()))
				.thenReturn(Optional.of(route));
		FlightPhaseResolver restarted = new FlightPhaseResolver(commands,
				new CommandParamsCodec(JsonMapper.builder().build()));

		assertThat(restarted.resolve(flying("AUTO", 3).state())).isEqualTo(FlightPhase.LANDING);
		assertThat(restarted.resolve(flying("AUTO", 2).state())).isEqualTo(FlightPhase.AIRBORNE);
		verify(commands, times(1)).findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(eq(1), any());
	}

	@Test
	void afterARestartAnAcceptedLandIsLandingAgainButARejectedUploadIsNothing() {
		CommandRepository commands = mock(CommandRepository.class);
		CommandEntity land = new CommandEntity();
		land.setType(CommandType.LAND);
		land.setStatus(CommandStatus.ACCEPTED);
		land.setParams("{}");
		when(commands.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(eq(1), any())).thenReturn(Optional.of(land));
		FlightPhaseResolver restarted = new FlightPhaseResolver(commands,
				new CommandParamsCodec(JsonMapper.builder().build()));
		assertThat(restarted.resolve(flying("AUTO", 2).state())).isEqualTo(FlightPhase.LANDING);

		land.setStatus(CommandStatus.REJECTED);
		FlightPhaseResolver another = new FlightPhaseResolver(commands, new CommandParamsCodec(JsonMapper.builder().build()));
		assertThat(another.resolve(flying("AUTO", 2).state())).isEqualTo(FlightPhase.AIRBORNE);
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
		return event(type, status, Map.of());
	}

	private static CommandCompletedEvent event(CommandType type, CommandStatus status, Map<String, Object> params) {
		return new CommandCompletedEvent(new CommandDto(UUID.randomUUID(), 1, type, params, status, null,
				Telemetry.T0, Instant.EPOCH, null, null));
	}

	private static Telemetry flying(String mode, int missionSeq) {
		return drone().mode(mode).armed(true).altRel(80.0).groundSpeed(20.0).missionSeq(missionSeq);
	}

	/** The params of a ROUTE / MISSION_UPLOAD of n waypoints, with or without the core's landing sequence. */
	private static Map<String, Object> upload(int n, boolean loop, boolean landing) {
		Map<String, Object> params = new HashMap<>();
		params.put("waypoints", Collections.nCopies(n, List.of(38.61, 39.28, 120.0)));
		params.put("loop", loop);
		if (landing) {
			params.put("landing", Map.of("approach", List.of(38.59, 39.3, 60.0), "land", List.of(38.6, 39.3)));
		}
		return params;
	}

}
