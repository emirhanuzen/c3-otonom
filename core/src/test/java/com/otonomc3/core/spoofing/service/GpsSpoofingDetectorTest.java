package com.otonomc3.core.spoofing.service;

import static com.otonomc3.core.spoofing.service.SpoofTelemetry.T0;
import static com.otonomc3.core.spoofing.service.SpoofTelemetry.flying;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.config.GpsSpoofingProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class GpsSpoofingDetectorTest {

	private GpsSpoofingDetector detector;

	@BeforeEach
	void setUp() {
		detector = new GpsSpoofingDetector(GpsSpoofingProperties.defaults());
	}

	/** Evaluates the message at second t (the evaluation's time and the message's timestamp alike). */
	private Optional<GpsSpoofingAssessment> at(double t, SpoofTelemetry telemetry) {
		return detector.evaluate(1, telemetry.at(t).message(), T0.plusMillis(Math.round(t * 1000)));
	}

	/** Evaluates the same telemetry once a second from `from` to `to` (inclusive); the last result. */
	private Optional<GpsSpoofingAssessment> each(int from, int to, SpoofTelemetry telemetry) {
		Optional<GpsSpoofingAssessment> last = Optional.empty();
		for (int t = from; t <= to; t++) {
			last = at(t, telemetry);
		}
		return last;
	}

	private static List<GpsSpoofSymptom> symptoms(Optional<GpsSpoofingAssessment> assessment) {
		return assessment.map(a -> a.findings().stream().map(GpsSpoofingAssessment.Finding::symptom).toList())
				.orElse(List.of());
	}

	@Test
	void aCleanFlightShowsNothing() {
		assertThat(each(0, 60, flying())).isEmpty();
		assertThat(detector.current(1)).isEmpty();
	}

	@Test
	void unknownValuesNeverShowASymptom() {
		// An older adapter: no raw GPS, no EKF, no wind; speeds alone.
		assertThat(each(0, 30, flying().olderAdapter().groundSpeed(40.0).airSpeed(20.0))).isEmpty();
		assertThat(each(31, 60, flying().gpsSpeed(null).groundSpeed(null).airSpeed(null).noEkf()
				.satellites(null).hdop(null))).isEmpty();
	}

	@Nested
	class PositionJump {

		@Test
		void aJumpFurtherThanTheSpeedAllowsIsSeenAtOnce() {
			at(0, flying());
			// 22 m/s x 1 s x 1.5 + 50 m = 83 m allowed; 400 m is a jump.
			Optional<GpsSpoofingAssessment> jump = at(1, flying().gpsNorthM(400));
			assertThat(symptoms(jump)).containsExactly(GpsSpoofSymptom.POSITION_JUMP);
			assertThat(jump.get().level()).isEqualTo(AlarmSeverity.WARNING);
			assertThat(jump.get().findings().get(0).text()).isEqualTo("Konum sıçraması: 400 m / 1,0 sn (en fazla 83 m)");
		}

		@Test
		void movingAtItsSpeedIsNoJump() {
			at(0, flying());
			assertThat(at(1, flying().gpsNorthM(80))).isEmpty();      // within 83 m
			assertThat(at(2, flying().gpsNorthM(160))).isEmpty();     // 80 m in the next second
		}

		@Test
		void positionsTooFarApartInTimeOrRepeatedAreNotCompared() {
			at(0, flying());
			assertThat(at(6, flying().gpsNorthM(1000))).isEmpty();    // 6 s gap > max-sample-gap 5 s
			// The same message again (same timestamp) is not compared with itself.
			assertThat(detector.evaluate(1, flying().gpsNorthM(1000).at(6).message(), T0.plusSeconds(7))).isEmpty();
		}

		@Test
		void withoutAKnownSpeedNoJumpIsJudged() {
			at(0, flying().gpsSpeed(null).groundSpeed(null));
			assertThat(at(1, flying().gpsSpeed(null).groundSpeed(null).gpsNorthM(1000))).isEmpty();
		}

		@Test
		void anUnknownPositionIsForgotten() {
			at(0, flying());
			at(1, flying().gpsPosition(null, null));
			assertThat(at(2, flying().gpsNorthM(1000))).isEmpty();    // nothing to compare with
		}

	}

	@Nested
	class SpeedMismatch {

		// GPS 36 m/s, air 22 m/s, wind 2: 14 - 2 = 12 m/s more than the wind explains (tolerance 6).
		private SpoofTelemetry mismatched() {
			return flying().gpsSpeed(36.0);
		}

		@Test
		void aMismatchIsSeenAfterItsDuration() {
			assertThat(each(0, 4, mismatched())).isEmpty();
			Optional<GpsSpoofingAssessment> seen = at(5, mismatched());
			assertThat(symptoms(seen)).containsExactly(GpsSpoofSymptom.SPEED_MISMATCH);
			assertThat(seen.get().findings().get(0).text())
					.isEqualTo("Yer/hava hızı uyumsuz: yer 36,0 m/s, hava 22,0 m/s, rüzgâr 2,0 m/s");
		}

		@Test
		void theWindExplainsUpToMaxWind() {
			// A 14 m/s wind explains a 14 m/s difference; an unknown wind counts as max-wind-ms (15).
			assertThat(each(0, 20, mismatched().wind(14.0))).isEmpty();
			assertThat(each(21, 40, mismatched().wind(null))).isEmpty();
			// A wind estimate above max-wind-ms (the spoofed velocity pulls it up) counts as 15: 50 - 22 - 15 = 13.
			assertThat(symptoms(each(41, 50, flying().gpsSpeed(50.0).wind(30.0))))
					.containsExactly(GpsSpoofSymptom.SPEED_MISMATCH);
		}

		@Test
		void withoutTheGpsSpeedTheGroundSpeedIsCompared() {
			assertThat(symptoms(each(0, 5, flying().gpsSpeed(null).groundSpeed(36.0))))
					.containsExactly(GpsSpoofSymptom.SPEED_MISMATCH);
		}

		@Test
		void aShortMismatchIsNotSeen() {
			each(0, 3, mismatched());
			assertThat(each(4, 30, flying())).isEmpty();
		}

	}

	@Nested
	class AltitudeDivergence {

		@Test
		void theDifferenceIsMeasuredFromItsValueAtTakeOff() {
			// GPS 12 m above the barometer from the start: that is the baseline, not a symptom.
			assertThat(each(0, 20, flying().gpsAlt(1112.0))).isEmpty();
			// Then GPS climbs 35 m more than the barometer: seen after 5 s.
			assertThat(each(21, 25, flying().gpsAlt(1147.0))).isEmpty();
			Optional<GpsSpoofingAssessment> seen = at(26, flying().gpsAlt(1147.0));
			assertThat(symptoms(seen)).containsExactly(GpsSpoofSymptom.ALTITUDE_DIVERGENCE);
			assertThat(seen.get().findings().get(0).text())
					.isEqualTo("GPS/barometrik irtifa farkı büyüyor: GPS 1147 m, barometrik 1100 m (kalkıştan beri +35 m)");
		}

		@Test
		void aDivergenceDownwardsCountsToo() {
			at(0, flying());
			assertThat(symptoms(each(1, 6, flying().gpsAlt(1060.0)))).containsExactly(GpsSpoofSymptom.ALTITUDE_DIVERGENCE);
		}

		@Test
		void aDifferenceWithinTheThresholdIsNoSymptom() {
			at(0, flying());
			assertThat(each(1, 30, flying().gpsAlt(1129.0))).isEmpty();
		}

	}

	@Nested
	class EkfRejection {

		@Test
		void theGpsGlitchingFlagIsSeenAfterItsDuration() {
			SpoofTelemetry flagged = flying().ekfFlags(0x1FF | (1 << 15));
			assertThat(each(0, 2, flagged)).isEmpty();
			Optional<GpsSpoofingAssessment> seen = at(3, flagged);
			assertThat(symptoms(seen)).containsExactly(GpsSpoofSymptom.EKF_REJECTION);
			assertThat(seen.get().findings().get(0).text()).isEqualTo("EKF GPS'i reddediyor: GPS hatası bayrağı, varyans 0,10");
		}

		@Test
		void aHighVelocityOrPositionTestRatioIsSeen() {
			assertThat(symptoms(each(0, 3, flying().ekfVariance(0.95, 0.2)))).containsExactly(GpsSpoofSymptom.EKF_REJECTION);
			detector.forget(1);
			Optional<GpsSpoofingAssessment> position = each(0, 3, flying().ekfVariance(null, 0.85));
			assertThat(position.get().findings().get(0).text()).isEqualTo("EKF GPS'i reddediyor: varyans 0,85 (en fazla 0,80)");
		}

		@Test
		void aRatioBelowTheThresholdIsNoSymptom() {
			assertThat(each(0, 30, flying().ekfVariance(0.7, 0.75))).isEmpty();
		}

	}

	@Nested
	class SatelliteAnomaly {

		@Test
		void aSuddenJumpInTheSatelliteCountIsSeen() {
			at(0, flying().satellites(10));
			Optional<GpsSpoofingAssessment> seen = at(1, flying().satellites(18));
			assertThat(symptoms(seen)).containsExactly(GpsSpoofSymptom.SATELLITE_ANOMALY);
			assertThat(seen.get().findings().get(0).text())
					.isEqualTo("Uydu/HDOP ani değişimi: uydu sayısı 10 sn içinde 10 ile 18 arası");
		}

		@Test
		void aSuddenHdopChangeIsSeen() {
			at(0, flying().hdop(2.0));
			assertThat(at(1, flying().hdop(0.6)).get().findings().get(0).text())
					.isEqualTo("Uydu/HDOP ani değişimi: HDOP 10 sn içinde 0,6 ile 2,0 arası");
		}

		@Test
		void aSlowChangeOutsideTheWindowIsNoSymptom() {
			for (int t = 0; t <= 60; t += 3) {
				// One satellite more every 3 s: at most 4 within any 10 s.
				assertThat(at(t, flying().satellites(8 + t / 3))).isEmpty();
			}
		}

		@Test
		void aLossOfTheFixIsNotASpoofer() {
			// GPS lost (fix 1, 0 satellites) and back: GPS_DEGRADED's business, not a spoofing symptom.
			at(0, flying().satellites(12));
			at(1, flying().fixType(1).satellites(0).gpsPosition(null, null).gpsAlt(null).gpsSpeed(null));
			assertThat(at(2, flying().satellites(12))).isEmpty();
		}

	}

	@Nested
	class Levels {

		@Test
		void twoSymptomsAtOnceAreCritical() {
			at(0, flying());
			Optional<GpsSpoofingAssessment> both = each(1, 6, flying().gpsAlt(1150.0).ekfVariance(0.9, 0.9));
			assertThat(symptoms(both)).containsExactly(GpsSpoofSymptom.ALTITUDE_DIVERGENCE, GpsSpoofSymptom.EKF_REJECTION);
			assertThat(both.get().level()).isEqualTo(AlarmSeverity.CRITICAL);
			assertThat(both.get().title()).isEqualTo("GPS sahteciliği olası");
			assertThat(both.get().message()).startsWith("GPS sahteciliği olası: GPS/barometrik irtifa farkı büyüyor: ")
					.contains("; EKF GPS'i reddediyor: varyans 0,90");
		}

		@Test
		void oneSymptomIsNeverCriticalHoweverLongItLasts() {
			at(0, flying());
			for (int t = 1; t <= 120; t++) {
				Optional<GpsSpoofingAssessment> one = at(t, flying().gpsAlt(1200.0));
				one.ifPresent(a -> assertThat(a.level()).isEqualTo(AlarmSeverity.WARNING));
			}
			assertThat(detector.current(1).get().title()).isEqualTo("GPS sahteciliği şüphesi");
		}

		@Test
		void theCriticalThresholdIsConfigurableButNeverBelowTwo() {
			GpsSpoofingProperties d = GpsSpoofingProperties.defaults();
			assertThatThrownBy(() -> new GpsSpoofingProperties(true, 1, d.symptomHold(), d.releaseFactor(),
					d.jumpToleranceM(), d.jumpSpeedFactor(), d.maxSampleGap(), d.speedToleranceMs(), d.maxWindMs(),
					d.speedDuration(), d.altitudeDivergenceM(), d.altitudeDuration(), d.ekfVariance(), d.ekfDuration(),
					d.satelliteWindow(), d.satelliteJump(), d.hdopJump()))
					.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("critical-symptoms");

			detector = new GpsSpoofingDetector(new GpsSpoofingProperties(true, 3, d.symptomHold(), d.releaseFactor(),
					d.jumpToleranceM(), d.jumpSpeedFactor(), d.maxSampleGap(), d.speedToleranceMs(), d.maxWindMs(),
					d.speedDuration(), d.altitudeDivergenceM(), d.altitudeDuration(), d.ekfVariance(), d.ekfDuration(),
					d.satelliteWindow(), d.satelliteJump(), d.hdopJump()));
			at(0, flying());
			assertThat(each(1, 6, flying().gpsAlt(1150.0).ekfVariance(0.9, 0.9)).get().level())
					.isEqualTo(AlarmSeverity.WARNING);
		}

		@Test
		void theDetectionCanBeTurnedOff() {
			GpsSpoofingProperties d = GpsSpoofingProperties.defaults();
			detector = new GpsSpoofingDetector(new GpsSpoofingProperties(false, 2, d.symptomHold(), d.releaseFactor(),
					d.jumpToleranceM(), d.jumpSpeedFactor(), d.maxSampleGap(), d.speedToleranceMs(), d.maxWindMs(),
					d.speedDuration(), d.altitudeDivergenceM(), d.altitudeDuration(), d.ekfVariance(), d.ekfDuration(),
					d.satelliteWindow(), d.satelliteJump(), d.hdopJump()));
			at(0, flying());
			assertThat(each(1, 10, flying().gpsAlt(1150.0).ekfVariance(0.9, 0.9))).isEmpty();
		}

	}

	@Nested
	class Hysteresis {

		@Test
		void aSymptomIsHeldForSymptomHoldAfterItWasLastSeen() {
			at(0, flying());
			at(1, flying().gpsNorthM(400));                           // one jump at second 1
			Optional<GpsSpoofingAssessment> held = at(10, flying().gpsNorthM(400));
			assertThat(symptoms(held)).containsExactly(GpsSpoofSymptom.POSITION_JUMP);
			assertThat(held.get().findings().get(0).text()).endsWith(" · 9 sn önce");
			assertThat(at(15, flying().gpsNorthM(400))).isPresent();  // 14 s after
			assertThat(at(16, flying().gpsNorthM(400))).isEmpty();    // 15 s: gone
			assertThat(detector.current(1)).isEmpty();
		}

		@Test
		void criticalGoesDownToWarningOnlyAfterTheHold() {
			at(0, flying());
			assertThat(each(1, 6, flying().gpsAlt(1150.0).ekfVariance(0.9, 0.9)).get().level())
					.isEqualTo(AlarmSeverity.CRITICAL);
			// The EKF recovers at second 7; the altitude stays off: CRITICAL for 15 s more, then WARNING.
			for (int t = 7; t <= 20; t++) {
				assertThat(at(t, flying().gpsAlt(1150.0)).get().level()).as("second %d", t)
						.isEqualTo(AlarmSeverity.CRITICAL);
			}
			Optional<GpsSpoofingAssessment> warning = at(21, flying().gpsAlt(1150.0));
			assertThat(warning.get().level()).isEqualTo(AlarmSeverity.WARNING);
			assertThat(symptoms(warning)).containsExactly(GpsSpoofSymptom.ALTITUDE_DIVERGENCE);
		}

		@Test
		void aContinuousSymptomStaysOnUntilBelowTheReleaseThreshold() {
			at(0, flying());
			each(1, 6, flying().gpsAlt(1135.0));                     // +35 m: on
			// +26 m is below 30 but above 30 x 0.8 = 24: still seen now (no "sn önce").
			Optional<GpsSpoofingAssessment> still = at(7, flying().gpsAlt(1126.0));
			assertThat(still.get().findings().get(0).text()).doesNotContain("önce");
			// +20 m: released; only held from second 7 on.
			assertThat(at(8, flying().gpsAlt(1120.0)).get().findings().get(0).text()).endsWith(" · 1 sn önce");
			// And above 30 again needs the full duration before it is seen anew.
			for (int t = 9; t <= 13; t++) {
				assertThat(at(t, flying().gpsAlt(1135.0)).get().findings().get(0).text()).contains("önce");
			}
			assertThat(at(14, flying().gpsAlt(1135.0)).get().findings().get(0).text()).doesNotContain("önce");
		}

		@Test
		void sustainedGoesOnAfterItsDurationAndOffBelowRelease() {
			GpsSpoofingDetector.Sustained sustained = new GpsSpoofingDetector.Sustained();
			Duration five = Duration.ofSeconds(5);
			assertThat(sustained.update(true, true, T0, five)).isFalse();
			assertThat(sustained.update(true, true, T0.plusSeconds(4), five)).isFalse();
			assertThat(sustained.update(true, true, T0.plusSeconds(5), five)).isTrue();
			assertThat(sustained.update(false, true, T0.plusSeconds(6), five)).isTrue();   // release holds it
			assertThat(sustained.update(false, false, T0.plusSeconds(7), five)).isFalse();
			assertThat(sustained.update(true, true, T0.plusSeconds(8), five)).isFalse();   // starts over
		}

	}

	@Nested
	class OnTheGround {

		@Test
		void aDroneOnTheGroundIsNotCheckedAndIsForgotten() {
			assertThat(each(0, 10, flying().onGround().gpsAlt(1200.0).ekfVariance(2.0, 2.0).gpsSpeed(30.0)))
					.isEmpty();
			// In the air, then landed: what was seen is gone at once.
			at(20, flying());
			assertThat(each(21, 26, flying().gpsAlt(1150.0))).isPresent();
			assertThat(at(27, flying().onGround().gpsAlt(1150.0))).isEmpty();
			assertThat(detector.current(1)).isEmpty();
		}

		@Test
		void eachTakeOffTakesANewAltitudeBaseline() {
			at(0, flying());
			at(1, flying().onGround());
			// A new flight where GPS reads 50 m above the barometer from the start: that is its baseline.
			assertThat(each(2, 30, flying().gpsAlt(1150.0))).isEmpty();
		}

	}

}
