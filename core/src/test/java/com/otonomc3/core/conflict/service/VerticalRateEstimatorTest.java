package com.otonomc3.core.conflict.service;

import static com.otonomc3.core.alarm.AlarmTestData.T0;
import static com.otonomc3.core.alarm.AlarmTestData.drone;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import com.otonomc3.core.alarm.rule.DronePair;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.Test;

/** The sustained vertical speed (docs/design/carpisma-uyarisi.md, 3.8). */
class VerticalRateEstimatorTest {

	private static final double LAT = 38.6;
	private static final double LON = 39.3;

	private final VerticalRateEstimator climbs = new VerticalRateEstimator();

	@Test
	void onlyWhatTwoSamplesShareIsCarriedOn() {
		assertThat(sample(0, -0.6)).isEqualTo(-0.6); // the first sample, as it is
		assertThat(sample(1, 2.25)).isZero(); // the pitch up of a second
		assertThat(sample(2, -1.6)).isZero();
		assertThat(sample(3, -1.5)).isEqualTo(-1.5); // a descent that holds: the smaller of the two
		assertThat(sample(4, -2.0)).isEqualTo(-1.5);
		assertThat(sample(5, -0.4)).isEqualTo(-0.4); // levelling off counts at once
	}

	@Test
	void theSameMessageAGapAndAForgottenDroneStartAsExpected() {
		sample(0, -2);
		sample(1, 2);
		assertThat(sample(1, 2)).isZero();
		assertThat(sample(10, 2)).isEqualTo(2);
		climbs.retain(Set.of());
		assertThat(sample(11, -3)).isEqualTo(-3);
	}

	/** The gate delays a real descent by one sample and no more: it still raises the warning. */
	@Test
	void aSteadyDescentOntoAnotherDroneIsStillARisk() {
		ConflictDetector detector = new ConflictDetector(ConflictProperties.defaults());
		DronePair pair = new DronePair(1, 2);

		ConflictAssessment assessment = null;
		for (int second = 0; second < 2; second++) {
			// 40 m above a level drone that comes the other way, sinking 2 m/s: inside its cylinder within 30 s.
			List<DroneLiveState> states = List.of(
					at(drone(1).at(LAT, LON, 1040.0 - 2 * second).ned(0, 10, 2).build(), second),
					at(drone(2).at(LAT, LON + 0.0046, 1000.0).ned(0, -10, 0).build(), second));
			assessment = detector.assess(detector.tracks(states), T0.plusSeconds(second)).get(pair);
		}

		assertThat(assessment.verticalM()).isGreaterThan(20);
		assertThat(assessment.level()).isNotEqualTo(ConflictLevel.NONE);
	}

	private double sample(int second, double vUp) {
		return climbs.update(1, T0.plusSeconds(second), vUp);
	}

	/** The same state with its message's time moved this many seconds on. */
	private static DroneLiveState at(DroneLiveState state, int second) {
		TelemetryMessageDto m = state.message();
		TelemetryMessageDto message = new TelemetryMessageDto(m.schemaVersion(), m.sessionId(), m.droneId(), m.seq(),
				T0.plusSeconds(second), m.position(), m.velocity(), m.battery(), m.gps(), m.status(), m.home(),
				m.attitude(), m.terrain(), m.navigation(), m.simFaults());
		return new DroneLiveState(message, state.lastSeenAt(), state.age(), state.linkStatus());
	}

}
