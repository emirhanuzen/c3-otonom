package com.otonomc3.core.mission.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.persistence.DroneMissionEntity;
import com.otonomc3.core.mission.persistence.MissionEntity;
import com.otonomc3.core.mission.persistence.MissionRepository;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class MissionProgressServiceTest {

	private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");
	private static final UUID SESSION = UUID.fromString("6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e");
	private static final int DRONE = 2;
	private static final long MISSION = 7;
	/** A square of four ~1112 m legs. */
	private static final List<MissionWaypointDto> SQUARE = List.of(
			new MissionWaypointDto(38.60, 39.28, 100.0), new MissionWaypointDto(38.61, 39.28, 100.0),
			new MissionWaypointDto(38.61, 39.2928, 100.0), new MissionWaypointDto(38.60, 39.2928, 100.0));

	@Mock
	private DroneMissionService droneMissions;

	@Mock
	private MissionRepository missionRepository;

	private final MissionCodec codec = new MissionCodec(JsonMapper.builder().build());
	private final MutableClock clock = new MutableClock(T0);
	private MissionProgressService service;
	private DroneMissionEntity assignment;
	private MissionEntity mission;

	@BeforeEach
	void setUp() {
		service = new MissionProgressService(droneMissions, missionRepository, codec, clock);
		assignment = new DroneMissionEntity();
		assignment.setDroneId(DRONE);
		assignment.setMissionId(MISSION);
		assignment.setAssignedAt(T0.minusSeconds(60));
		mission = new MissionEntity();
		mission.setId(MISSION);
		mission.setName("Şafak Operasyonu");
		mission.setWaypoints(codec.write(SQUARE));
		mission.setLoop(true);
		lenient().when(droneMissions.findAll()).thenReturn(List.of(assignment));
		lenient().when(missionRepository.findAllById(anyList())).thenReturn(List.of(mission));
		lenient().when(droneMissions.isAssignedMissionOnBoard(anyInt())).thenReturn(true);
	}

	@Test
	void emptyWithoutAssignedMission() {
		when(droneMissions.findAll()).thenReturn(List.of());

		assertThat(service.progress(message(DRONE, 2, 38.605, 39.28))).isEmpty();
	}

	@Test
	void otherDronesHaveNoProgress() {
		assertThat(service.progress(message(9, 2, 38.605, 39.28))).isEmpty();
	}

	@Test
	void progressOfTheMissionOnBoard() {
		MissionProgress progress = service.progress(message(DRONE, 2, 38.605, 39.28)).orElseThrow();

		assertThat(progress.fraction()).isCloseTo(0.125, within(0.005));
		assertThat(progress.lap()).isEqualTo(1);
	}

	@Test
	void countsALapWhenTheItemGoesFromTheLastWaypointBackToTheFirst() {
		service.progress(message(DRONE, 4, 38.61, 39.2928));
		service.progress(message(DRONE, 5, 38.60, 39.2928));
		MissionProgress closing = service.progress(message(DRONE, 1, 38.60, 39.2864)).orElseThrow();
		MissionProgress next = service.progress(message(DRONE, 2, 38.60, 39.28)).orElseThrow();

		assertThat(closing.lap()).isEqualTo(1);
		assertThat(closing.fraction()).isCloseTo(0.875, within(0.005));
		assertThat(next.lap()).isEqualTo(2);
		assertThat(next.fraction()).isZero();
	}

	@Test
	void theFirstItemOfAFreshAssignmentIsNoLap() {
		MissionProgress progress = service.progress(message(DRONE, 1, 38.59, 39.28)).orElseThrow();

		assertThat(progress.lap()).isEqualTo(1);
		assertThat(progress.fraction()).isZero();
	}

	@Test
	void aNewAssignmentStartsTheLapsAgain() {
		service.progress(message(DRONE, 4, 38.61, 39.2928));
		service.progress(message(DRONE, 1, 38.605, 39.2928));
		service.progress(message(DRONE, 2, 38.60, 39.28));
		assignment.setAssignedAt(T0);
		clock.advanceSeconds(2);

		assertThat(service.progress(message(DRONE, 2, 38.60, 39.28)).orElseThrow().lap()).isEqualTo(1);
	}

	@Test
	void theLandingSequenceAfterTheLoopStopsTheProgressWhereTheDroneLeftIt() {
		// 4 waypoints, looped: DO_JUMP at 5, the landing sequence 6..9 (the battery failsafe jumped there).
		service.progress(message(DRONE, 3, 38.61, 39.2864));
		MissionProgress landing = service.progress(message(DRONE, 6, 38.605, 39.30)).orElseThrow();
		MissionProgress touchdown = service.progress(message(DRONE, 9, 38.60, 39.28)).orElseThrow();

		assertThat(landing.phase()).isEqualTo(MissionProgress.Phase.STOPPED);
		assertThat(landing.fraction()).isCloseTo(0.25, within(0.005));      // item 3 reached, no part of a leg
		assertThat(landing.lap()).isEqualTo(1);
		assertThat(landing.deviationM()).isNull();
		assertThat(touchdown.fraction()).isEqualTo(landing.fraction());
		// The landing's items are no laps: back on the mission, it is still lap 1.
		assertThat(service.progress(message(DRONE, 4, 38.61, 39.2928)).orElseThrow().lap()).isEqualTo(1);
	}

	@Test
	void theLandingSequenceAfterACompletedOpenMissionKeepsItCompleted() {
		mission.setLoop(false);
		service.progress(message(DRONE, 4, 38.60, 39.2928));                 // at the last waypoint

		MissionProgress landing = service.progress(message(DRONE, 5, 38.60, 39.29)).orElseThrow();

		assertThat(landing.phase()).isEqualTo(MissionProgress.Phase.COMPLETED);
		assertThat(landing.fraction()).isEqualTo(1);
	}

	@Test
	void theLandingSequenceRightAfterARestartUsesTheStoredItem() {
		assignment.setLastSeq(3);

		MissionProgress landing = service.progress(message(DRONE, 7, 38.605, 39.30)).orElseThrow();

		assertThat(landing.phase()).isEqualTo(MissionProgress.Phase.STOPPED);
		assertThat(landing.fraction()).isCloseTo(0.25, within(0.005));
	}

	@Test
	void notOnBoardUsesTheLastReportedItemWithoutThePosition() {
		when(droneMissions.isAssignedMissionOnBoard(DRONE)).thenReturn(false);
		assignment.setLastSeq(3);

		// The drone flies a GOTO elsewhere; its item number belongs to that.
		MissionProgress progress = service.progress(message(DRONE, 1, 38.0, 39.0)).orElseThrow();

		assertThat(progress.fraction()).isCloseTo(0.25, within(0.005));
		// Replaced before it was completed.
		assertThat(progress.phase()).isEqualTo(MissionProgress.Phase.STOPPED);
	}

	@Test
	void followsTheMissionSeqOfEveryNewMessage() {
		MissionProgress first = service.progress(message(DRONE, 2, 38.605, 39.28)).orElseThrow();
		MissionProgress second = service.progress(message(DRONE, 3, 38.61, 39.2864)).orElseThrow();
		MissionProgress third = service.progress(message(DRONE, 4, 38.605, 39.2928)).orElseThrow();

		assertThat(first.fraction()).isCloseTo(0.125, within(0.005));
		assertThat(second.fraction()).isCloseTo(0.375, within(0.005));
		assertThat(third.fraction()).isCloseTo(0.625, within(0.005));
	}

	@Test
	void flyingToTheFirstWaypointIsTheApproach() {
		// ~1112 m south of the first waypoint.
		MissionProgress progress = service.progress(message(DRONE, 1, 38.59, 39.28)).orElseThrow();

		assertThat(progress.phase()).isEqualTo(MissionProgress.Phase.APPROACH);
		assertThat(progress.toFirstM()).isCloseTo(1112, within(5.0));
		assertThat(progress.fraction()).isZero();
	}

	@Test
	void leavingAutoStopsTheMission() {
		MissionProgress progress = service.progress(message(DRONE, "RTL", 2, 38.605, 39.28)).orElseThrow();

		assertThat(progress.phase()).isEqualTo(MissionProgress.Phase.STOPPED);
		assertThat(progress.fraction()).isCloseTo(0.125, within(0.005));
		// An unknown mode stops nothing.
		assertThat(service.progress(message(DRONE, null, 2, 38.605, 39.28)).orElseThrow().phase())
				.isEqualTo(MissionProgress.Phase.ACTIVE);
	}

	@Test
	void aCompletedMissionStaysCompletedAfterAnRtlAndWhenReplaced() {
		mission.setLoop(false);
		service.progress(message(DRONE, 3, 38.61, 39.2864));

		MissionProgress done = service.progress(message(DRONE, 4, 38.6005, 39.2928)).orElseThrow();
		MissionProgress rtl = service.progress(message(DRONE, "RTL", 4, 38.605, 39.285)).orElseThrow();
		when(droneMissions.isAssignedMissionOnBoard(DRONE)).thenReturn(false);
		assignment.setLastSeq(4);
		clock.advanceSeconds(2);
		MissionProgress replaced = service.progress(message(DRONE, 1, 38.0, 39.0)).orElseThrow();

		assertThat(done.phase()).isEqualTo(MissionProgress.Phase.COMPLETED);
		assertThat(rtl.phase()).isEqualTo(MissionProgress.Phase.COMPLETED);
		assertThat(replaced.phase()).isEqualTo(MissionProgress.Phase.COMPLETED);
		assertThat(replaced.fraction()).isEqualTo(1.0);
	}

	@Test
	void aNewAssignmentIsNotCompletedAnyMore() {
		mission.setLoop(false);
		service.progress(message(DRONE, 4, 38.6005, 39.2928));
		assignment.setAssignedAt(T0);
		clock.advanceSeconds(2);

		assertThat(service.progress(message(DRONE, 1, 38.59, 39.28)).orElseThrow().phase())
				.isEqualTo(MissionProgress.Phase.APPROACH);
	}

	@Test
	void readsTheDatabaseAtMostOncePerInterval() {
		service.progress(message(DRONE, 2, 38.605, 39.28));
		service.progress(message(DRONE, 2, 38.606, 39.28));
		clock.advanceSeconds(1);
		service.progress(message(DRONE, 2, 38.607, 39.28));

		verify(droneMissions, times(2)).findAll();
	}

	@Test
	void keepsTheLastPlansWhenTheDatabaseFails() {
		service.progress(message(DRONE, 2, 38.605, 39.28));
		when(droneMissions.findAll()).thenThrow(new DataAccessResourceFailureException("down"));
		clock.advanceSeconds(2);

		assertThat(service.progress(message(DRONE, 3, 38.61, 39.28))).isPresent();
	}

	private static TelemetryMessageDto message(int droneId, Integer seq, double lat, double lon) {
		return message(droneId, "AUTO", seq, lat, lon);
	}

	private static TelemetryMessageDto message(int droneId, String mode, Integer seq, double lat, double lon) {
		return new TelemetryMessageDto(2, SESSION, droneId, 1L, T0,
				new TelemetryMessageDto.Position(lat, lon, 1100.0, 100.0, 0.0), null, null, null,
				new TelemetryMessageDto.Status(mode, true, null, null, seq));
	}

	private static final class MutableClock extends Clock {

		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advanceSeconds(long seconds) {
			now = now.plusSeconds(seconds);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	}

}
