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
 * @param clearAfter          an alarm clears once its widened warn condition has not been seen for this long
 *                            (CRITICAL first goes down to WARNING, after criticalHold)
 * @param turnPrediction      true: a drone that is turning is predicted along an arc at its turn rate (section 3.6);
 *                            false: every drone flies straight on, as before
 * @param turnRateDegS        the turn prediction starts when the smoothed turn rate (from the course of vn/ve) is
 *                            above this in turnConfirmations samples in a row, all to the same side
 * @param turnConfirmations   how many samples in a row; at least 1
 * @param turnLimitDeg        the predicted turn stops after this much (180: half a loiter circle), then the drone
 *                            flies straight on
 * @param commandCheckM       the check before a command (section 11): a warning when the new target's loiter circle
 *                            comes nearer than this to another airborne drone's target or circle in the same band
 *                            (warnVerticalM); the command is never blocked
 * @param loiterRadiusM       the loiter circle around a target, as the fleet's WP_LOITER_RAD (SITL plane.parm: 80 m)
 * @param commandCheckRaiseM  the altitude the warning offers to add ("+30 m irtifayla gönder")
 * @param criticalHold        an alarm that went CRITICAL stays CRITICAL until its widened critical condition has not
 *                            been seen for this long (ISA-18.2: one approach, one alarm, no flapping between levels)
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
		@DefaultValue("5s") Duration clearAfter,
		@DefaultValue("true") boolean turnPrediction,
		@DefaultValue("5") double turnRateDegS,
		@DefaultValue("2") int turnConfirmations,
		@DefaultValue("180") double turnLimitDeg,
		@DefaultValue("150") double commandCheckM,
		@DefaultValue("80") double loiterRadiusM,
		@DefaultValue("30") double commandCheckRaiseM,
		@DefaultValue("10s") Duration criticalHold) {

	public ConflictProperties {
		if (!positive(lookahead) || !positive(criticalTime) || !positive(clearAfter) || !positive(criticalHold)) {
			throw new IllegalArgumentException(
					"otonom.conflict.lookahead, critical-time, clear-after and critical-hold must be positive");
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
		if (!(turnRateDegS > 0) || turnConfirmations < 1 || !(turnLimitDeg > 0 && turnLimitDeg <= 360)) {
			throw new IllegalArgumentException("otonom.conflict.turn-rate-deg-s must be positive, turn-confirmations at "
					+ "least 1 and turn-limit-deg within (0, 360]; were " + turnRateDegS + ", " + turnConfirmations
					+ ", " + turnLimitDeg);
		}
		if (!(commandCheckM > 0) || !(loiterRadiusM >= 0) || !(commandCheckRaiseM > 0)) {
			throw new IllegalArgumentException("otonom.conflict.command-check-m and command-check-raise-m must be "
					+ "positive and loiter-radius-m not negative");
		}
	}

	/** The defaults, as application.properties has them; for tests and callers without Spring. */
	public static ConflictProperties defaults() {
		return new ConflictProperties(true, Duration.ofSeconds(30), 150, 20, 50, 15, Duration.ofSeconds(15), 1.25, 2,
				Duration.ofSeconds(5), true, 5, 2, 180, 150, 80, 30, Duration.ofSeconds(10));
	}

	/** These settings with the turn prediction switched on or off. */
	public ConflictProperties withTurnPrediction(boolean on) {
		return new ConflictProperties(enabled, lookahead, warnHorizontalM, warnVerticalM, criticalHorizontalM,
				criticalVerticalM, criticalTime, releaseFactor, raiseConfirmations, clearAfter, on, turnRateDegS,
				turnConfirmations, turnLimitDeg, commandCheckM, loiterRadiusM, commandCheckRaiseM, criticalHold);
	}

	/** These settings with another critical hold. */
	public ConflictProperties withCriticalHold(Duration hold) {
		return new ConflictProperties(enabled, lookahead, warnHorizontalM, warnVerticalM, criticalHorizontalM,
				criticalVerticalM, criticalTime, releaseFactor, raiseConfirmations, clearAfter, turnPrediction,
				turnRateDegS, turnConfirmations, turnLimitDeg, commandCheckM, loiterRadiusM, commandCheckRaiseM, hold);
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
