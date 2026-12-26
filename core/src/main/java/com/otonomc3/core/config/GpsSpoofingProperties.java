package com.otonomc3.core.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the GPS spoofing detection (GPS_SPOOFING), under {@code otonom.gps-spoofing.*};
 * docs/design/gps-sahteciligi.md, sections 3 and 7. Only airborne, ONLINE drones are checked.
 *
 * @param enabled              false: no drone is checked, no GPS_SPOOFING alarm
 * @param criticalSymptoms     CRITICAL ("olası") from this many symptoms at once; at least 2, so one symptom is never
 *                             CRITICAL. One symptom is a WARNING ("şüphesi")
 * @param symptomHold          a symptom counts for this long after it was last seen (no flapping between levels)
 * @param releaseFactor        hysteresis of the continuous symptoms (speed, altitude, EKF): once on, a symptom stays
 *                             seen while its value is above threshold x this; in (0, 1]
 * @param jumpToleranceM       position jump: the raw GPS position moved more than speed x dt x jumpSpeedFactor plus
 *                             this between two evaluations
 * @param jumpSpeedFactor      ...; at least 1
 * @param maxSampleGap         two positions further apart in time than this are not compared
 * @param speedToleranceMs     ground/air speed mismatch: |GPS ground speed - airspeed| minus the wind is above this...
 * @param maxWindMs            ...the wind being the autopilot's estimate, at most this (this when unknown)...
 * @param speedDuration        ...for at least this long
 * @param altitudeDivergenceM  GPS altitude vs. barometric (EKF) altitude: their difference moved more than this from
 *                             what it was when the drone became airborne...
 * @param altitudeDuration     ...for at least this long
 * @param ekfVariance          EKF: the GPS glitching flag, or the velocity / horizontal position test ratio at or
 *                             above this...
 * @param ekfDuration          ...for at least this long
 * @param satelliteWindow      satellites / HDOP: within this window...
 * @param satelliteJump        ...the satellite count changed by at least this...
 * @param hdopJump             ...or the HDOP by at least this
 */
@ConfigurationProperties("otonom.gps-spoofing")
public record GpsSpoofingProperties(
		@DefaultValue("true") boolean enabled,
		@DefaultValue("2") int criticalSymptoms,
		@DefaultValue("15s") Duration symptomHold,
		@DefaultValue("0.8") double releaseFactor,
		@DefaultValue("50") double jumpToleranceM,
		@DefaultValue("1.5") double jumpSpeedFactor,
		@DefaultValue("5s") Duration maxSampleGap,
		@DefaultValue("6") double speedToleranceMs,
		@DefaultValue("15") double maxWindMs,
		@DefaultValue("5s") Duration speedDuration,
		@DefaultValue("30") double altitudeDivergenceM,
		@DefaultValue("5s") Duration altitudeDuration,
		@DefaultValue("0.8") double ekfVariance,
		@DefaultValue("3s") Duration ekfDuration,
		@DefaultValue("10s") Duration satelliteWindow,
		@DefaultValue("5") int satelliteJump,
		@DefaultValue("1.0") double hdopJump) {

	public GpsSpoofingProperties {
		if (criticalSymptoms < 2) {
			throw new IllegalArgumentException("otonom.gps-spoofing.critical-symptoms must be at least 2 (one symptom "
					+ "is never CRITICAL), was " + criticalSymptoms);
		}
		if (!(releaseFactor > 0 && releaseFactor <= 1)) {
			throw new IllegalArgumentException(
					"otonom.gps-spoofing.release-factor must be in (0, 1], was " + releaseFactor);
		}
		if (jumpSpeedFactor < 1) {
			throw new IllegalArgumentException(
					"otonom.gps-spoofing.jump-speed-factor must be at least 1, was " + jumpSpeedFactor);
		}
		if (!(jumpToleranceM > 0) || !(speedToleranceMs > 0) || maxWindMs < 0 || !(altitudeDivergenceM > 0)
				|| !(ekfVariance > 0) || satelliteJump < 1 || !(hdopJump > 0)) {
			throw new IllegalArgumentException("otonom.gps-spoofing thresholds must be positive (max-wind-ms not "
					+ "negative)");
		}
		for (Duration duration : new Duration[] { symptomHold, maxSampleGap, satelliteWindow }) {
			if (duration.isNegative() || duration.isZero()) {
				throw new IllegalArgumentException("otonom.gps-spoofing symptom-hold, max-sample-gap and "
						+ "satellite-window must be positive");
			}
		}
		for (Duration duration : new Duration[] { speedDuration, altitudeDuration, ekfDuration }) {
			if (duration.isNegative()) {
				throw new IllegalArgumentException("otonom.gps-spoofing durations must not be negative");
			}
		}
	}

	/** The defaults above (for tests and for code built without Spring). */
	public static GpsSpoofingProperties defaults() {
		return new GpsSpoofingProperties(true, 2, Duration.ofSeconds(15), 0.8, 50, 1.5, Duration.ofSeconds(5), 6, 15,
				Duration.ofSeconds(5), 30, Duration.ofSeconds(5), 0.8, Duration.ofSeconds(3), Duration.ofSeconds(10), 5,
				1.0);
	}

}
