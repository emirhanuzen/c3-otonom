package com.otonomc3.core.alarm.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import com.otonomc3.core.config.GpsSpoofingProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.spoofing.service.GpsSpoofingDetector;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GpsSpoofingRuleTest {

	private static final Instant T0 = Instant.parse("2026-12-27T10:00:00Z");

	private MutableClock clock;
	private GpsSpoofingDetector detector;
	private GpsSpoofingRule rule;

	@BeforeEach
	void setUp() {
		clock = new MutableClock(T0);
		detector = new GpsSpoofingDetector(GpsSpoofingProperties.defaults());
		rule = new GpsSpoofingRule(detector, clock);
	}

	/**
	 * Drone 1 at second t, airborne (unless onGround), with the GPS altitude gpsAltOffset above the barometer and
	 * the given EKF velocity test ratio.
	 */
	private DroneLiveState state(int t, double gpsAltOffset, double ekfVariance, LinkStatus link, boolean onGround) {
		clock.set(T0.plusSeconds(t));
		TelemetryMessageDto message = new TelemetryMessageDto(2, UUID.nameUUIDFromBytes(new byte[] { 1 }), 1, (long) t,
				T0.plusSeconds(t), new TelemetryMessageDto.Position(38.6, 39.3, 1100.0, onGround ? 0.0 : 100.0, 0.0),
				new TelemetryMessageDto.Velocity(onGround ? 0.0 : 22.0, onGround ? 0.0 : 22.0, 0.0),
				new TelemetryMessageDto.Battery(80, 15.8),
				new TelemetryMessageDto.Gps(3, 12, 38.6, 39.3, 1100.0 + gpsAltOffset, onGround ? 0.0 : 22.0, 0.8),
				new TelemetryMessageDto.Status("AUTO", !onGround), null, null, null, null, null,
				new TelemetryMessageDto.Ekf(0, ekfVariance, 0.1, 0.05), new TelemetryMessageDto.Wind(2.0, 270.0));
		return new DroneLiveState(message, T0.plusSeconds(t), Duration.ZERO, link);
	}

	private Optional<AlarmCondition> online(int t, double gpsAltOffset, double ekfVariance) {
		return rule.evaluate(state(t, gpsAltOffset, ekfVariance, LinkStatus.ONLINE, false));
	}

	@Test
	void oneSymptomIsAWarningAndTwoAreCritical() {
		online(0, 0, 0.1);
		Optional<AlarmCondition> warning = Optional.empty();
		for (int t = 1; t <= 6; t++) {
			warning = online(t, 50, 0.1);
		}
		assertThat(warning).hasValueSatisfying(condition -> {
			assertThat(condition.type()).isEqualTo(AlarmType.GPS_SPOOFING);
			assertThat(condition.severity()).isEqualTo(AlarmSeverity.WARNING);
			assertThat(condition.message()).startsWith("GPS sahteciliği şüphesi: GPS/barometrik irtifa farkı büyüyor");
		});

		Optional<AlarmCondition> critical = Optional.empty();
		for (int t = 7; t <= 10; t++) {
			critical = online(t, 50, 0.95);
		}
		assertThat(critical).hasValueSatisfying(condition -> {
			assertThat(condition.severity()).isEqualTo(AlarmSeverity.CRITICAL);
			assertThat(condition.message()).startsWith("GPS sahteciliği olası: ").contains("EKF GPS'i reddediyor");
		});
	}

	@Test
	void staleOrLostDataRaisesNothing() {
		for (LinkStatus link : new LinkStatus[] { LinkStatus.STALE, LinkStatus.LOST }) {
			for (int t = 0; t <= 20; t++) {
				assertThat(rule.evaluate(state(t, t == 0 ? 0 : 50, 0.95, link, false))).as("%s at %d", link, t).isEmpty();
			}
		}
		// The detector saw none of it: its first ONLINE evaluation takes the baseline then.
		assertThat(online(21, 50, 0.1)).isEmpty();
		assertThat(detector.current(1)).isEmpty();
	}

	@Test
	void aLinkGapNeitherRaisesNorClearsBehindTheEnginesBack() {
		online(0, 0, 0.1);
		for (int t = 1; t <= 6; t++) {
			online(t, 50, 0.1);
		}
		// STALE: the rule says nothing (the engine freezes the alarm); the detector keeps its state.
		assertThat(rule.evaluate(state(7, 50, 0.1, LinkStatus.STALE, false))).isEmpty();
		assertThat(detector.current(1)).isPresent();
		assertThat(online(8, 50, 0.1)).hasValueSatisfying(
				condition -> assertThat(condition.severity()).isEqualTo(AlarmSeverity.WARNING));
	}

	@Test
	void aDroneOnTheGroundRaisesNothing() {
		for (int t = 0; t <= 20; t++) {
			assertThat(rule.evaluate(state(t, t == 0 ? 0 : 50, 0.95, LinkStatus.ONLINE, true))).isEmpty();
		}
		assertThat(detector.current(1)).isEmpty();
	}

	/** A clock the test moves. */
	private static final class MutableClock extends Clock {

		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void set(Instant instant) {
			now = instant;
		}

		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	}

}
