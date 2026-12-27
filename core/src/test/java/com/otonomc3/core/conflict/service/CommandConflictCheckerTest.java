package com.otonomc3.core.conflict.service;

import static com.otonomc3.core.alarm.AlarmTestData.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.otonomc3.core.command.mapper.CommandParamsCodec;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.conflict.dto.CommandConflictDto;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CommandConflictCheckerTest {

	private static final double LAT0 = 38.6;
	private static final double LON0 = 39.3;
	/** Every drone of the test: altMsl 1000 at altRel 100, so its home is at 900 m. */
	private static final double ALT = 100;

	private final DroneLiveStateService live = mock(DroneLiveStateService.class);
	private final CommandRepository commands = mock(CommandRepository.class);
	private final List<DroneLiveState> states = new ArrayList<>();
	private CommandConflictChecker checker;

	@BeforeEach
	void setUp() {
		checker = checker(ConflictProperties.defaults());
		when(live.findAll()).thenAnswer(invocation -> List.copyOf(states));
		when(live.find(any(Integer.class))).thenAnswer(invocation -> states.stream()
				.filter(state -> state.droneId() == (int) invocation.getArgument(0)).findFirst());
		states.add(drone(1).status("GUIDED", true).at(LAT0 - lat(2000), LON0, 1000.0).build());
	}

	@Test
	void aTargetNextToAnotherDronesLoiterCircleIsWarnedOf() {
		// IHA-2 circles its GOTO target 200 m north of ours: the 80 m circles are 40 m apart.
		guided(2, north(200), ALT);

		List<CommandConflictDto> warnings = checker.check(1, LAT0, LON0, ALT);

		assertThat(warnings).singleElement().satisfies(warning -> {
			assertThat(warning.droneId()).isEqualTo(1);
			assertThat(warning.peerDroneId()).isEqualTo(2);
			assertThat(warning.kind()).isEqualTo(CommandConflictDto.CIRCLE);
			assertThat(warning.distanceM()).isEqualTo(40);
			assertThat(warning.raisedClear()).isTrue();
			assertThat(warning.message()).isEqualTo("IHA-2'nin bekleme dairesine 40 m, aynı irtifa");
		});
	}

	@Test
	void aTargetNearAnotherDronesTargetIsWarnedOfAsTheTarget() {
		guided(2, north(100), ALT + 8);

		assertThat(checker.check(1, LAT0, LON0, ALT)).singleElement().satisfies(warning -> {
			assertThat(warning.kind()).isEqualTo(CommandConflictDto.TARGET);
			assertThat(warning.message()).isEqualTo("IHA-2'nin hedefine 100 m, irtifa farkı 8 m");
		});
	}

	@Test
	void onlyTheSameAltitudeBandAndNearCirclesCount() {
		guided(2, north(100), ALT + 20); // 20 m: out of the band
		guided(3, north(320), ALT); // circles 160 m apart
		assertThat(checker.check(1, LAT0, LON0, ALT)).isEmpty();
	}

	@Test
	void thirtyMetresHigherDoesNotClearADroneFifteenMetresAbove() {
		guided(2, north(100), ALT + 15);
		guided(3, north(-100), ALT - 15);

		List<CommandConflictDto> warnings = checker.check(1, LAT0, LON0, ALT);

		assertThat(warnings).extracting(CommandConflictDto::peerDroneId, CommandConflictDto::raisedClear)
				.containsExactly(org.assertj.core.groups.Tuple.tuple(2, false),
						org.assertj.core.groups.Tuple.tuple(3, true));
	}

	@Test
	void theTargetOfADroneInAutoIsTheLastWaypointOfItsOpenMission() {
		states.add(drone(2).status("AUTO", true).at(LAT0 + lat(3000), LON0, 1000.0).build());
		onBoard(2, CommandType.MISSION_UPLOAD, "{\"waypoints\":[[38.7,39.3,100],[" + (LAT0 + lat(50)) + "," + LON0
				+ ",100]],\"loop\":false,\"startSeq\":1}");

		assertThat(checker.check(1, LAT0, LON0, ALT)).extracting(CommandConflictDto::message)
				.containsExactly("IHA-2'nin hedefine 50 m, aynı irtifa");
	}

	@Test
	void aLoopedMissionHasNoTarget() {
		states.add(drone(2).status("AUTO", true).at(LAT0 + lat(50), LON0, 1000.0).build());
		onBoard(2, CommandType.MISSION_UPLOAD, "{\"waypoints\":[[38.7,39.3,100],[" + (LAT0 + lat(50)) + "," + LON0
				+ ",100]],\"loop\":true,\"startSeq\":1}");

		assertThat(checker.check(1, LAT0, LON0, ALT)).isEmpty();
		assertThat(checker.checkMission(1, List.of(new MissionWaypointDto(LAT0 + lat(50), LON0, ALT)), true))
				.isEmpty();
	}

	@Test
	void aGotoInTheTerrainFrameIsNotCompared() {
		states.add(drone(2).status("GUIDED", true).at(LAT0 + lat(3000), LON0, 1000.0).build());
		onBoard(2, CommandType.GOTO, "{\"lat\":" + LAT0 + ",\"lon\":" + LON0 + ",\"alt\":100,\"altFrame\":\"TERRAIN\"}");

		assertThat(checker.check(1, LAT0, LON0, ALT)).isEmpty();
	}

	@Test
	void aDroneInRtlHoldsAtItsHomeAtTheRtlAltitude() {
		DroneLiveState rtl = drone(2).status("RTL", true).at(LAT0 + lat(2000), LON0, 1000.0).build();
		TelemetryMessageDto m = rtl.message();
		states.add(new DroneLiveState(new TelemetryMessageDto(m.schemaVersion(), m.sessionId(), 2, m.seq(),
				m.timestamp(), m.position(), m.velocity(), m.battery(), m.gps(), m.status(),
				new TelemetryMessageDto.Home(LAT0 + lat(60), LON0, 900.0), null, null, null,
				new TelemetryMessageDto.SimFaults(false, null, false, null, false, false, 130.0)),
				rtl.lastSeenAt(), rtl.age(), rtl.linkStatus()));

		assertThat(checker.check(1, LAT0, LON0, 120)).extracting(CommandConflictDto::message)
				.containsExactly("IHA-2'nin hedefine 60 m, irtifa farkı 10 m");
		assertThat(checker.check(1, LAT0, LON0, ALT)).isEmpty(); // 30 m below the RTL altitude
	}

	@Test
	void theRtlAltitudeOfTheStatusCountsWithoutASimulator() {
		DroneLiveState rtl = drone(2).status("RTL", true).at(LAT0 + lat(2000), LON0, 1000.0).build();
		TelemetryMessageDto m = rtl.message();
		states.add(new DroneLiveState(new TelemetryMessageDto(m.schemaVersion(), m.sessionId(), 2, m.seq(),
				m.timestamp(), m.position(), m.velocity(), m.battery(), m.gps(),
				new TelemetryMessageDto.Status("RTL", true, null, null, null, 130.0),
				new TelemetryMessageDto.Home(LAT0 + lat(60), LON0, 900.0)),
				rtl.lastSeenAt(), rtl.age(), rtl.linkStatus()));

		assertThat(checker.check(1, LAT0, LON0, 120)).extracting(CommandConflictDto::message)
				.containsExactly("IHA-2'nin hedefine 60 m, irtifa farkı 10 m");
	}

	@Test
	void aLoiteringDroneHoldsWhereItIs() {
		states.add(drone(2).status("LOITER", true).at(LAT0 + lat(90), LON0, 1000.0).build());

		assertThat(checker.check(1, LAT0, LON0, ALT)).extracting(CommandConflictDto::message)
				.containsExactly("IHA-2'nin hedefine 90 m, aynı irtifa");
	}

	@Test
	void dronesOnTheGroundLostOrInOtherModesAreNotCompared() {
		states.add(drone(2).status("LOITER", false).altRel(0.0).at(LAT0, LON0, 900.0).build());
		states.add(drone(3).status("LOITER", true).link(LinkStatus.LOST).at(LAT0, LON0, 1000.0).build());
		states.add(drone(4).status("LAND", true).at(LAT0, LON0, 1000.0).build());

		assertThat(checker.check(1, LAT0, LON0, ALT)).isEmpty();
	}

	@Test
	void anUnknownHomeAltitudeGivesNoWarning() {
		states.set(0, drone(1).status("GUIDED", true).altRel(null).at(LAT0, LON0, 1000.0).build());
		guided(2, north(50), ALT);

		assertThat(checker.check(1, LAT0, LON0, ALT)).isEmpty();
	}

	@Test
	void targetsSentTogetherAreComparedWithTheOnesBefore() {
		states.add(drone(2).status("GUIDED", true).at(LAT0, LON0 + 0.05, 1000.0).build());
		CommandConflictChecker.Target first = checker.target(1, LAT0, LON0, ALT).orElseThrow();
		CommandConflictChecker.Target second = checker.target(2, LAT0 + lat(120), LON0, ALT).orElseThrow();

		List<CommandConflictDto> warnings = checker.check(List.of(first, second), Set.of(1, 2));

		assertThat(warnings).singleElement().satisfies(warning -> {
			assertThat(warning.droneId()).isEqualTo(2);
			assertThat(warning.peerDroneId()).isEqualTo(1);
			assertThat(warning.message()).isEqualTo("IHA-1'in hedefine 120 m, aynı irtifa");
		});
	}

	@Test
	void switchedOffItWarnsOfNothing() {
		guided(2, north(50), ALT);
		ConflictProperties on = ConflictProperties.defaults();
		ConflictProperties off = new ConflictProperties(false, on.lookahead(), 150, 20, 50, 15, on.criticalTime(),
				1.25, 2, on.clearAfter(), true, 5, 2, 180, 150, 80, 30, Duration.ofSeconds(10));

		assertThat(checker(off).check(1, LAT0, LON0, ALT)).isEmpty();
	}

	@Test
	void theSuffixFollowsHowTheNumberIsRead() {
		assertThat(List.of(1, 2, 3, 6, 9, 10, 20, 40, 70, 100, 1000).stream().map(CommandConflictChecker::genitive))
				.containsExactly("'in", "'nin", "'ün", "'nın", "'un", "'un", "'nin", "'ın", "'in", "'ün", "'in");
	}

	// --- Helpers -------------------------------------------------------------------------

	private CommandConflictChecker checker(ConflictProperties properties) {
		return new CommandConflictChecker(live, commands, new CommandParamsCodec(JsonMapper.builder().build()),
				properties);
	}

	/** An airborne drone in GUIDED, far away, with a GOTO (ACCEPTED) to this many metres north of LAT0 at this alt. */
	private void guided(int droneId, double targetLat, double alt) {
		states.add(drone(droneId).status("GUIDED", true).at(LAT0 + lat(3000 + droneId * 500), LON0, 1000.0).build());
		onBoard(droneId, CommandType.GOTO, "{\"lat\":" + targetLat + ",\"lon\":" + LON0 + ",\"alt\":" + alt + "}");
	}

	private void onBoard(int droneId, CommandType type, String params) {
		CommandEntity command = new CommandEntity();
		command.setDroneId(droneId);
		command.setType(type);
		command.setStatus(CommandStatus.ACCEPTED);
		command.setParams(params);
		when(commands.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(eq(droneId), any()))
				.thenReturn(Optional.of(command));
	}

	private static double north(double metres) {
		return LAT0 + lat(metres);
	}

	private static double lat(double metres) {
		return Math.toDegrees(metres / ConflictGeometry.EARTH_RADIUS_M);
	}

}
