package com.otonomc3.core.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the collision warning between drones (COLLISION_RISK), under {@code otonom.conflict.*};
 * docs/design/carpisma-uyarisi.md, sections 3.4, 3.5 and 4.4.
 *
 * <p>Every pair of airborne drones is predicted lookahead ahead with constant velocities. A pair is at risk when
 * it comes within a protection cylinder (horizontal radius, vertical half height) within the lookahead:
 * WARNING for the warn cylinder, CRITICAL for the critical one within criticalTime. Being inside a cylinder now
 * counts too, whatever the prediction.
 *
 * @param enabled             false: no pair is checked, no COLLISION_RISK alarm
 * @param lookahead           how far ahead the pairs are predicted (T)
 * @param warnHorizontalM     the warn cylinder's horizontal radius
 * @param warnVerticalM       the warn cylinder's vertical half height (decision 3: 20 m, so the planned 20 m
 *                            separation of crossing missions does not warn)
 * @param criticalHorizontalM the critical cylinder's horizontal radius; below warnHorizontalM
 * @param criticalVerticalM   the critical cylinder's vertical half height; below warnVerticalM
 * @param criticalTime        CRITICAL when the critical cylinder is entered within this; at most lookahead
 * @param releaseFactor       hysteresis: an active alarm is kept until the pair is outside its cylinder (and
 *                            critical time) widened by this factor; at least 1
 * @param raiseConfirmations  a WARNING is raised only after this many evaluations in a row show it (CRITICAL at once)
 * @param clearAfter          an alarm goes down (CRITICAL to WARNING, WARNING to cleared) once its widened condition
 *                            has not been seen for this long
 */
@ConfigurationProperties("otonom.conflict")
public record ConflictProperties(
		@DefaultValue("true") boolean enabled,
		@DefaultValue("30s") Duration lookahead,
		@DefaultValue("150") double warnHorizontalM,
		@DefaultValue("20") double warnVerticalM,
		@DefaultValue("50") double criticalHorizontalM,
		@DefaultValue("15") double criticalVerticalM,
		@DefaultValue("15s") Duration criticalTime,
		@DefaultValue("1.25") double releaseFactor,
		@DefaultValue("2") int raiseConfirmations,
		@DefaultValue("5s") Duration clearAfter) {

	public ConflictProperties {
		if (!positive(lookahead) || !positive(criticalTime) || !positive(clearAfter)) {
			throw new IllegalArgumentException("otonom.conflict.lookahead, critical-time and clear-after must be positive");
		}
		if (!(criticalHorizontalM > 0) || !(criticalVerticalM > 0)) {
			throw new IllegalArgumentException("otonom.conflict.critical-horizontal-m and critical-vertical-m must be positive");
		}
		if (!(criticalHorizontalM < warnHorizontalM) || !(criticalVerticalM < warnVerticalM)) {
			throw new IllegalArgumentException("otonom.conflict critical thresholds (" + criticalHorizontalM + " m / "
					+ criticalVerticalM + " m) must be less than the warning ones (" + warnHorizontalM + " m / "
					+ warnVerticalM + " m)");
		}
		if (criticalTime.compareTo(lookahead) > 0) {
			throw new IllegalArgumentException("otonom.conflict.critical-time (" + criticalTime
					+ ") must not be longer than lookahead (" + lookahead + ")");
		}
		if (!(releaseFactor >= 1)) {
			throw new IllegalArgumentException("otonom.conflict.release-factor must be at least 1, was " + releaseFactor);
		}
		if (raiseConfirmations < 1) {
			throw new IllegalArgumentException(
					"otonom.conflict.raise-confirmations must be at least 1, was " + raiseConfirmations);
		}
	}

	private static boolean positive(Duration duration) {
		return duration != null && !duration.isNegative() && !duration.isZero();
	}

	public double lookaheadS() {
		return lookahead.toMillis() / 1000.0;
	}

	public double criticalTimeS() {
		return criticalTime.toMillis() / 1000.0;
	}

}
