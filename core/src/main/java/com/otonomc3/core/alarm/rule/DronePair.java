package com.otonomc3.core.alarm.rule;

/**
 * Two different drones, the smaller id always first: (1, 2) and (2, 1) are the same pair. The key of an alarm
 * about a pair (low is its droneId, high its peerDroneId).
 */
public record DronePair(int low, int high) {

	public DronePair {
		if (low >= high) {
			throw new IllegalArgumentException("A drone pair needs low < high, was " + low + ", " + high);
		}
	}

	/** The pair of these two drones, in either order. */
	public static DronePair of(int a, int b) {
		return a < b ? new DronePair(a, b) : new DronePair(b, a);
	}

	public boolean contains(int droneId) {
		return droneId == low || droneId == high;
	}

}
