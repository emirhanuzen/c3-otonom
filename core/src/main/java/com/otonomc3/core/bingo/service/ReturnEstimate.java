package com.otonomc3.core.bingo.service;

/**
 * How much battery a drone needs to fly home and land, and how that compares with what it has
 * (ReturnBatteryEstimator).
 *
 * @param distanceM          straight-line distance to the home
 * @param speedMs            the return speed used
 * @param consumptionPerMin  battery percentage per minute used
 * @param consumptionMeasured true: consumptionPerMin was measured in this flight; false: the default
 * @param requiredPercent    the battery needed to fly home and land, rounded up
 * @param remainingPercent   the battery the drone has; null when unknown
 * @param level              how the remaining battery compares with the required one
 * @param unreachable        the required is more than the remaining plus otonom.bingo.unreachable-margin-percent:
 *                           the drone cannot make it home (its level is CRITICAL as well); false when unknown
 */
public record ReturnEstimate(double distanceM, double speedMs, double consumptionPerMin, boolean consumptionMeasured,
		int requiredPercent, Integer remainingPercent, Level level, boolean unreachable) {

	public enum Level {
		/** Enough battery, or the remaining one is unknown. */
		NORMAL,
		/** Below the required times otonom.bingo.warn-factor: bingo approaches. */
		WARNING,
		/** At or below the required: the drone must head home now. */
		CRITICAL
	}

}
