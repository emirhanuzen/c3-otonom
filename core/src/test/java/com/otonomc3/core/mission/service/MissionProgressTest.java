package com.otonomc3.core.mission.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import com.otonomc3.core.mission.dto.MissionWaypointDto;
import org.junit.jupiter.api.Test;

class MissionProgressTest {

	/** Two legs of ~1112 m due north. */
	private static final List<MissionWaypointDto> LINE = List.of(
			wp(38.60, 39.28), wp(38.61, 39.28), wp(38.62, 39.28));

	/** A square of four ~1112 m legs, flown as a loop: A north to B, east to C, south to D, back west to A. */
	private static final List<MissionWaypointDto> SQUARE = List.of(
			wp(38.60, 39.28), wp(38.61, 39.28), wp(38.61, 39.2928), wp(38.60, 39.2928));

	@Test
	void usesDistanceNotWaypointCount() {
		// Halfway along the first leg, flying to waypoint 2.
		MissionProgress progress = MissionProgress.of(LINE, false, 2, 38.605, 39.28, 0);

		assertThat(progress.fraction()).isCloseTo(0.25, within(0.005));
		assertThat(progress.lap()).isNull();
	}

	@Test
	void completedLegsPlusProjectionOnTheCurrentLeg() {
		assertThat(MissionProgress.of(LINE, false, 3, 38.61, 39.28, 0).fraction()).isCloseTo(0.5, within(0.005));
		// Off the leg sideways: only the part along the leg counts.
		assertThat(MissionProgress.of(LINE, false, 3, 38.615, 39.29, 0).fraction()).isCloseTo(0.75, within(0.005));
	}

	@Test
	void longerLegsWeighMore() {
		List<MissionWaypointDto> uneven = List.of(wp(38.60, 39.28), wp(38.61, 39.28), wp(38.64, 39.28));

		// The first leg is a quarter of the length, although it is half of the legs.
		assertThat(MissionProgress.of(uneven, false, 3, 38.61, 39.28, 0).fraction()).isCloseTo(0.25, within(0.005));
	}

	@Test
	void positionIsClampedToTheLeg() {
		assertThat(MissionProgress.of(LINE, false, 2, 38.59, 39.28, 0).fraction()).isZero();
		assertThat(MissionProgress.of(LINE, false, 2, 38.70, 39.28, 0).fraction()).isCloseTo(0.5, within(0.005));
	}

	@Test
	void beforeTheFirstWaypointIsZeroAndAfterTheLastIsOne() {
		assertThat(MissionProgress.of(LINE, false, 1, 38.0, 39.0, 0).fraction()).isZero();
		assertThat(MissionProgress.of(LINE, false, 4, 38.0, 39.0, 0).fraction()).isEqualTo(1.0);
	}

	@Test
	void flyingToTheFirstWaypointIsTheApproachWithItsDistance() {
		// ~2224 m south of the first waypoint.
		MissionProgress approach = MissionProgress.of(LINE, false, 1, 38.58, 39.28, 0);

		assertThat(approach.phase()).isEqualTo(MissionProgress.Phase.APPROACH);
		assertThat(approach.fraction()).isZero();
		assertThat(approach.toFirstM()).isCloseTo(2224, within(5.0));
		assertThat(approach.deviationM()).isNull();
		assertThat(MissionProgress.of(LINE, false, 1, null, null, 0).toFirstM()).isNull();
	}

	@Test
	void onTheLegsTheMissionIsActive() {
		MissionProgress progress = MissionProgress.of(LINE, false, 2, 38.605, 39.28, 0);

		assertThat(progress.phase()).isEqualTo(MissionProgress.Phase.ACTIVE);
		assertThat(progress.toFirstM()).isNull();
	}

	@Test
	void reachingTheLastWaypointOfAnOpenMissionCompletesIt() {
		// Circling ~100 m from the last waypoint (the NAV_LOITER_UNLIM).
		MissionProgress circling = MissionProgress.of(LINE, false, 3, 38.6191, 39.28, 0);
		// Still ~500 m away.
		MissionProgress arriving = MissionProgress.of(LINE, false, 3, 38.6155, 39.28, 0);

		assertThat(circling.phase()).isEqualTo(MissionProgress.Phase.COMPLETED);
		assertThat(circling.fraction()).isEqualTo(1.0);
		assertThat(arriving.phase()).isEqualTo(MissionProgress.Phase.ACTIVE);
		assertThat(MissionProgress.of(LINE, false, 4, null, null, 0).phase()).isEqualTo(MissionProgress.Phase.COMPLETED);
	}

	@Test
	void aLoopIsNeverCompleted() {
		assertThat(MissionProgress.of(SQUARE, true, 4, 38.60, 39.2928, 0).phase()).isEqualTo(MissionProgress.Phase.ACTIVE);
		// The way back to the first waypoint after a lap is no approach.
		assertThat(MissionProgress.of(SQUARE, true, 1, 38.60, 39.2864, 1).phase())
				.isEqualTo(MissionProgress.Phase.ACTIVE);
	}

	@Test
	void withoutPositionTheCurrentLegCountsAsNotStarted() {
		assertThat(MissionProgress.of(LINE, false, 3, null, null, 0).fraction()).isCloseTo(0.5, within(0.005));
	}

	@Test
	void unknownSeqOrNoLengthGivesNull() {
		assertThat(MissionProgress.of(LINE, false, null, 38.6, 39.28, 0)).isNull();
		assertThat(MissionProgress.of(List.of(wp(38.6, 39.28)), false, 1, 38.6, 39.28, 0)).isNull();
		assertThat(MissionProgress.of(List.of(wp(38.6, 39.28), wp(38.6, 39.28)), false, 2, 38.6, 39.28, 0)).isNull();
	}

	@Test
	void loopIncludesTheClosingLeg() {
		MissionProgress progress = MissionProgress.of(SQUARE, true, 3, 38.61, 39.28, 0);

		assertThat(progress.fraction()).isCloseTo(0.25, within(0.005));
		assertThat(progress.lap()).isEqualTo(1);
	}

	@Test
	void backToTheFirstWaypointAfterAWrapIsTheClosingLegOfThatLap() {
		// Halfway from D back to A, after the first wrap.
		MissionProgress progress = MissionProgress.of(SQUARE, true, 1, 38.60, 39.2864, 1);

		assertThat(progress.fraction()).isCloseTo(0.875, within(0.005));
		assertThat(progress.lap()).isEqualTo(1);
	}

	@Test
	void theDoJumpItemIsTheClosingLeg() {
		MissionProgress progress = MissionProgress.of(SQUARE, true, 5, 38.60, 39.2928, 0);

		assertThat(progress.fraction()).isCloseTo(0.75, within(0.005));
		assertThat(progress.lap()).isEqualTo(1);
	}

	@Test
	void nextLapStartsAtZero() {
		MissionProgress progress = MissionProgress.of(SQUARE, true, 2, 38.60, 39.28, 1);

		assertThat(progress.fraction()).isZero();
		assertThat(progress.lap()).isEqualTo(2);
	}

	private static MissionWaypointDto wp(double lat, double lon) {
		return new MissionWaypointDto(lat, lon, 100.0);
	}


	@Test
	void deviationIsTheDistanceFromTheCurrentLeg() {
		// Flying to waypoint 2 on the first leg (due north along 39.28), 0.001° of longitude east of it: ~87 m.
		MissionProgress progress = MissionProgress.of(LINE, false, 2, 38.605, 39.281, 0);

		assertThat(progress.deviationM()).isCloseTo(87.0, within(1.0));
		assertThat(MissionProgress.of(LINE, false, 2, 38.605, 39.28, 0).deviationM()).isCloseTo(0.0, within(0.01));
	}

	@Test
	void noDeviationWithoutPositionOrLeg() {
		assertThat(MissionProgress.of(LINE, false, 2, null, null, 0).deviationM()).isNull();
		assertThat(MissionProgress.of(LINE, false, 1, 38.6, 39.3, 0).deviationM()).isNull();
		assertThat(MissionProgress.of(LINE, false, 4, 38.6, 39.3, 0).deviationM()).isNull();
	}

}
