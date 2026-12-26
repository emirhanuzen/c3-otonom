package com.otonomc3.core.conflict.service;

import static com.otonomc3.core.alarm.AlarmTestData.T0;
import static com.otonomc3.core.alarm.AlarmTestData.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import com.otonomc3.core.alarm.rule.DronePair;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.conflict.service.ConflictGeometry.Relative;
import com.otonomc3.core.conflict.service.ConflictGeometry.Track;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.Test;

/** The prediction of ConflictGeometry and ConflictDetector (docs/design/carpisma-uyarisi.md, 8.1). */
class ConflictGeometryTest {

	private static final double LAT0 = 38.6;
	private static final double LON0 = 39.3;
	private static final double ALT0 = 1000;
	private static final DronePair PAIR = new DronePair(1, 2);

	private final ConflictDetector detector = new ConflictDetector(defaults());

	static ConflictProperties defaults() {
		return new ConflictProperties(true, Duration.ofSeconds(30), 150, 20, 50, 15, Duration.ofSeconds(15), 1.25, 2,
				Duration.ofSeconds(5));
	}

	@Test
	void headOnAtTheSameAltitudeMeetsAfterThirtySeconds() {
		ConflictAssessment a = assess(track(0, 0, 0, 0, 22, 0), track(1320, 0, 0, 0, -22, 0));

		assertThat(a.tCpaS()).isCloseTo(30, within(0.01));
		assertThat(a.cpaHorizontalM()).isLessThan(0.5);
		assertThat(a.cpaVerticalM()).isLessThan(0.01);
		// The critical cylinder (50 m) is entered at (1320 - 50) / 44 s, after the 15 s critical time: WARNING.
		assertThat(a.tLosCriticalS()).isCloseTo(1270 / 44.0, within(0.01));
		assertThat(a.tLosWarningS()).isCloseTo(1170 / 44.0, within(0.01));
		assertThat(a.level()).isEqualTo(ConflictLevel.WARNING);
		// The same pair, 15 s later, is CRITICAL: (660 - 50) / 44 = 13.9 s.
		assertThat(assess(track(0, 0, 0, 0, 22, 0), track(660, 0, 0, 0, -22, 0)).level())
				.isEqualTo(ConflictLevel.CRITICAL);
		assertThat(a.cpaLow().lon()).isCloseTo(a.cpaHigh().lon(), within(1e-5));
	}

	@Test
	void twentyFiveMetresApartIsNoRiskButEighteenWarns() {
		ConflictAssessment apart = assess(track(0, 0, 0, 0, 22, 0), track(660, 0, 25, 0, -22, 0));
		assertThat(apart.level()).isEqualTo(ConflictLevel.NONE);
		// 25 m is exactly the widened 20 x 1.25: the comparison is strict, so no alarm is kept either.
		assertThat(apart.releaseLevel()).isEqualTo(ConflictLevel.NONE);

		ConflictAssessment near = assess(track(0, 0, 0, 0, 22, 0), track(660, 0, 18, 0, -22, 0));
		assertThat(near.level()).isEqualTo(ConflictLevel.WARNING);
		assertThat(near.tLosCriticalS()).isNull();
	}

	@Test
	void crossingAtRightAnglesWithAHundredMetreMissWarnsOnly() {
		// A flies east, B north; the relative motion passes 100 m from A.
		double y0 = 500;
		double x0 = y0 + 100 * Math.sqrt(2);
		ConflictAssessment a = assess(track(-x0, 0, 0, 0, 22, 0), track(0, -y0, 0, 22, 0, 0));

		assertThat(a.cpaHorizontalM()).isCloseTo(100, within(0.5));
		assertThat(a.tCpaS()).isCloseTo((x0 + y0) / 44, within(0.01));
		assertThat(a.level()).isEqualTo(ConflictLevel.WARNING);
		assertThat(a.tLosCriticalS()).isNull();
	}

	@Test
	void aPairMovingApartHasNoClosestApproachAhead() {
		ConflictAssessment a = assess(track(0, 0, 0, 0, -22, 0), track(400, 0, 0, 0, 22, 0));

		assertThat(a.tCpaS()).isZero();
		assertThat(a.cpaHorizontalM()).isCloseTo(400, within(0.5));
		assertThat(a.level()).isEqualTo(ConflictLevel.NONE);
	}

	@Test
	void parallelAtTheSameSpeedOnlyCountsTheDistanceNow() {
		ConflictAssessment near = assess(track(0, 0, 0, 0, 22, 0), track(0, 100, 0, 0, 22, 0));
		assertThat(near.tCpaS()).isZero();
		assertThat(near.level()).isEqualTo(ConflictLevel.WARNING);
		assertThat(near.tLosWarningS()).isZero();

		assertThat(assess(track(0, 0, 0, 0, 22, 0), track(0, 170, 0, 0, 22, 0)).level()).isEqualTo(ConflictLevel.NONE);
	}

	@Test
	void aDroneClimbingIntoTheOthersAltitudeIsFoundAwayFromTheClosestApproach() {
		// Head-on at 16 m/s closing, 300 m apart: closest at 18.75 s, inside 150 m from 9.4 s to 28.1 s.
		// B starts 100 m below and climbs 8 m/s: within 20 m vertically from 10 s to 15 s only.
		ConflictAssessment a = assess(track(0, 0, 0, 0, 8, 0), track(300, 0, -100, 0, -8, 8));

		assertThat(a.tCpaS()).isCloseTo(18.75, within(0.01));
		assertThat(a.cpaVerticalM()).isCloseTo(50, within(0.01)); // at the CPA alone: no risk
		assertThat(a.level()).isEqualTo(ConflictLevel.WARNING);
		assertThat(a.tLosWarningS()).isCloseTo(10, within(0.01));
		assertThat(a.tLosCriticalS()).isNull();
	}

	@Test
	void aClosestApproachBeyondTheHorizonIsNoRisk() {
		Relative relative = ConflictGeometry.relative(track(0, 0, 0, 0, 22, 0), track(3000, 0, 0, 0, -22, 0));

		assertThat(ConflictGeometry.closestApproach(relative, 30).tCpaS()).isEqualTo(30);
		assertThat(ConflictGeometry.lossOfSeparation(relative, 150, 20, 30)).isEmpty();
		assertThat(detector.assess(PAIR, track(0, 0, 0, 0, 22, 0), track(3000, 0, 0, 0, -22, 0), T0)).isEmpty();
	}

	@Test
	void anOldMessageIsMovedForwardByItsAge() {
		Track track = ConflictDetector.track(drone(1).at(LAT0, LON0, ALT0).ned(20, 0, -2)
				.link(LinkStatus.ONLINE, Duration.ofMillis(1500)).build());

		assertThat(north(track)).isCloseTo(30, within(0.01));
		assertThat(track.altMsl()).isCloseTo(ALT0 + 3, within(0.001));
	}

	@Test
	void fallsBackToHeadingAndGroundSpeedThenToTheDistanceNow() {
		Track fromHeading = ConflictDetector.track(drone(1).at(LAT0, LON0, ALT0).heading(90.0)
				.velocity(new TelemetryMessageDto.Velocity(20.0, 22.0, 1.5)).link(LinkStatus.ONLINE, Duration.ZERO)
				.build());
		assertThat(fromHeading.ve()).isCloseTo(20, within(1e-9));
		assertThat(fromHeading.vn()).isCloseTo(0, within(1e-9));
		assertThat(fromHeading.vUp()).isEqualTo(1.5);
		assertThat(fromHeading.velocityKnown()).isTrue();

		Track noVelocity = ConflictDetector.track(drone(2).at(LAT0, LON0, ALT0).link(LinkStatus.ONLINE, Duration.ZERO)
				.build());
		assertThat(noVelocity.velocityKnown()).isFalse();

		// Head-on in fact, but without a velocity only the distance now (660 m) counts.
		Track moving = track(660, 0, 0, 0, -22, 0);
		assertThat(detector.assess(PAIR, noVelocity, moving, T0)).isEmpty();
		ConflictAssessment near = detector.assess(PAIR, noVelocity, track(100, 0, 0, 0, -22, 0), T0).orElseThrow();
		assertThat(near.predicted()).isFalse();
		assertThat(near.tCpaS()).isZero();
		assertThat(detector.assess(PAIR, noVelocity, track(100, 0, 0, 0, -22, 0), T0).orElseThrow().level())
				.isEqualTo(ConflictLevel.WARNING);
	}

	@Test
	void slowDriftCountsAsNoVelocity() {
		Track slow = ConflictDetector.track(drone(1).at(LAT0, LON0, ALT0).ned(2, 1, 0)
				.link(LinkStatus.ONLINE, Duration.ZERO).build());
		assertThat(slow.vn()).isZero();
		assertThat(slow.ve()).isZero();
	}

	@Test
	void theFlatPlaneIsWithinATenthOfAPercentAtFiveKilometres() {
		double bearing = Math.toRadians(45);
		double distance = 5000;
		double lat2 = LAT0 + Math.toDegrees(distance * Math.cos(bearing) / ConflictGeometry.EARTH_RADIUS_M);
		double lon2 = LON0 + Math.toDegrees(distance * Math.sin(bearing)
				/ (ConflictGeometry.EARTH_RADIUS_M * Math.cos(Math.toRadians(LAT0))));
		Relative relative = ConflictGeometry.relative(new Track(LAT0, LON0, ALT0, 0, 0, 0, true),
				new Track(lat2, lon2, ALT0, 0, 0, 0, true));

		double geodesic = haversine(LAT0, LON0, lat2, lon2);
		assertThat(Math.abs(relative.horizontalDistance() - geodesic) / geodesic).isLessThan(0.001);
	}

	@Test
	void onlyOnlineAirborneDronesWithAnAltitudeAreTracked() {
		Map<Integer, Track> tracks = detector.tracks(java.util.List.of(
				drone(1).build(),
				drone(2).status("AUTO", false).build(),
				drone(3).link(LinkStatus.STALE).build(),
				drone(4).link(LinkStatus.LOST).build(),
				drone(7).altRel(null).build(), // flight phase UNKNOWN: armed, no height or speed
				drone(5).at(LAT0, LON0, null).build(),
				drone(6).altRel(2.0).build()));

		assertThat(tracks).containsOnlyKeys(1);
	}

	// --- Helpers -------------------------------------------------------------------------

	private ConflictAssessment assess(Track low, Track high) {
		Optional<ConflictAssessment> assessment = detector.assess(PAIR, low, high, T0);
		assertThat(assessment).isPresent();
		return assessment.get();
	}

	/** A track x metres east and y north of the reference point, z above it, with this velocity. */
	static Track track(double x, double y, double z, double vn, double ve, double vUp) {
		double lat = LAT0 + Math.toDegrees(y / ConflictGeometry.EARTH_RADIUS_M);
		double lon = LON0 + Math.toDegrees(x / (ConflictGeometry.EARTH_RADIUS_M * Math.cos(Math.toRadians(LAT0))));
		return new Track(lat, lon, ALT0 + z, vn, ve, vUp, true);
	}

	private static double north(Track track) {
		return Math.toRadians(track.lat() - LAT0) * ConflictGeometry.EARTH_RADIUS_M;
	}

	private static double haversine(double lat1, double lon1, double lat2, double lon2) {
		double dLat = Math.toRadians(lat2 - lat1);
		double dLon = Math.toRadians(lon2 - lon1);
		double h = Math.pow(Math.sin(dLat / 2), 2)
				+ Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
		return 2 * ConflictGeometry.EARTH_RADIUS_M * Math.asin(Math.sqrt(h));
	}

}
