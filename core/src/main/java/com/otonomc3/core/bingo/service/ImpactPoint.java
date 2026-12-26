package com.otonomc3.core.bingo.service;

/**
 * Where a drone that cannot make it home is estimated to come down if it heads straight home now
 * (ReturnBatteryEstimator#impactPoint). Only an estimate: the battery, the wind and the glide all differ from
 * what it assumes; nothing is done with it automatically.
 *
 * @param lat              estimated impact point, on the straight line from the drone to its home
 * @param lon              estimated impact point
 * @param radiusM          uncertainty radius around it (m)
 * @param distanceM        from the drone to the point (m): the powered part plus the glide
 * @param poweredM         the part flown under power until the battery is spent (m)
 * @param glideM           the part glided after the motor stops: height above home x glide ratio (m)
 * @param secondsToImpact  powered time plus gliding time, at the return speed
 * @param zoneName         the effective no-fly zone the point lies in; null when none (or not checked)
 */
public record ImpactPoint(double lat, double lon, double radiusM, double distanceM, double poweredM, double glideM,
		double secondsToImpact, String zoneName) {

	public boolean insideZone() {
		return zoneName != null;
	}

	public ImpactPoint withZone(String zone) {
		return new ImpactPoint(lat, lon, radiusM, distanceM, poweredM, glideM, secondsToImpact, zone);
	}

}
