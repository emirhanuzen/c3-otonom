package com.otonomc3.core.mission.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Set;

import com.otonomc3.core.mission.dto.MissionWaypointDto;
import org.junit.jupiter.api.Test;

class MissionGeometryTest {

	/** North 2.2 km, then back south-east: a 150° turn at the second waypoint. */
	private static final List<MissionWaypointDto> HAIRPIN = List.of(
			wp(38.60, 39.28), wp(38.62, 39.28), wp(38.6044, 39.2915));

	@Test
	void turnAnglesAtTheWaypoints() {
		assertThat(MissionGeometry.turnAt(HAIRPIN, false, 1)).isCloseTo(150.0, within(1.0));
		// Straight on.
		assertThat(MissionGeometry.turnAt(List.of(wp(38.60, 39.28), wp(38.61, 39.28), wp(38.62, 39.28)), false, 1))
				.isCloseTo(0.0, within(0.01));
		// The ends of an open mission have no turn.
		assertThat(MissionGeometry.turnAt(HAIRPIN, false, 0)).isNull();
		assertThat(MissionGeometry.turnAt(HAIRPIN, false, 2)).isNull();
	}

	@Test
	void sharpTurnsAboveTheLimit() {
		assertThat(MissionGeometry.sharpTurns(HAIRPIN, false, 120))
				.singleElement().satisfies(turn -> assertThat(turn.index()).isEqualTo(1));
		assertThat(MissionGeometry.sharpTurns(HAIRPIN, false, 160)).isEmpty();
	}

	@Test
	void aLoopTurnsAtItsFirstAndLastWaypointsToo() {
		// Back and forth between two points: 180° at both.
		List<MissionWaypointDto> shuttle = List.of(wp(38.60, 39.28), wp(38.62, 39.28));

		assertThat(MissionGeometry.sharpTurns(shuttle, true, 120)).extracting(MissionGeometry.Turn::index)
				.containsExactly(0, 1);
		assertThat(MissionGeometry.sharpTurns(shuttle, false, 120)).isEmpty();
	}

	@Test
	void smoothingAddsTwoPointsAfterTheCornerAndLeavesNoSharpTurn() {
		MissionGeometry.Smoothed smoothed = MissionGeometry.smoothCorners(HAIRPIN, false, 120, 120, Set.of());

		assertThat(smoothed.waypoints()).hasSize(5);
		assertThat(smoothed.added()).containsExactly(2, 3);
		// The corner itself stays, the new points keep its altitude.
		assertThat(smoothed.waypoints().get(1)).isEqualTo(HAIRPIN.get(1));
		assertThat(smoothed.waypoints().get(2).alt()).isEqualTo(HAIRPIN.get(1).alt());
		// p1 is one turn radius straight past the corner (north).
		assertThat(smoothed.waypoints().get(2).lat()).isGreaterThan(HAIRPIN.get(1).lat());
		assertThat(MissionGeometry.sharpTurns(smoothed.waypoints(), false, 120)).isEmpty();
	}

	@Test
	void smoothingKeepsEarlierAddedPointsAndSkipsShortLegs() {
		MissionGeometry.Smoothed smoothed = MissionGeometry.smoothCorners(HAIRPIN, false, 120, 120, Set.of(2));
		assertThat(smoothed.added()).containsExactly(2, 3, 4);

		// Legs shorter than two turn radii: no room, nothing is added.
		List<MissionWaypointDto> tight = List.of(wp(38.600, 39.28), wp(38.601, 39.28), wp(38.6002, 39.2801));
		assertThat(MissionGeometry.smoothCorners(tight, false, 120, 120, Set.of()).waypoints()).isEqualTo(tight);
	}

	private static MissionWaypointDto wp(double lat, double lon) {
		return new MissionWaypointDto(lat, lon, 100.0);
	}

}
