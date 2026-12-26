package com.otonomc3.core.conflict.service;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The gated turn rate of each drone (docs/design/carpisma-uyarisi.md, section 3.6), from the course of its ground
 * velocity (vn/ve, else ground speed along the heading) in the samples the collision warning gets once a second.
 *
 * <p>Per sample: the raw rate is the change of course since the previous sample over the time between their
 * messages, wrapped to ±180°; the smoothed rate is an exponential average of the raw ones ({@link #SMOOTHING}).
 * The rate is used only once the smoothed one has been above the threshold in the configured number of samples in a
 * row, all to the same side; otherwise the drone is predicted in a straight line. A drone too slow for a course
 * ({@link ConflictDetector#MIN_PREDICTION_SPEED}), a gap of more than {@link #MAX_GAP} between its messages, or a
 * drone left out of the prediction, starts again from nothing. The same message seen again changes nothing.
 *
 * <p>Not thread-safe: only the alarm evaluation, which never runs concurrently, updates it.
 */
public class TurnRateEstimator {

	/** Weight of the newest raw rate in the smoothed one. */
	static final double SMOOTHING = 0.5;
	/** Messages further apart than this give no rate: the history starts again. */
	static final Duration MAX_GAP = Duration.ofSeconds(3);

	private final double thresholdRadS;
	private final int confirmations;
	private final Map<Integer, History> histories = new HashMap<>();

	/**
	 * @param thresholdDegS the smoothed turn rate must be above this...
	 * @param confirmations ...in this many samples in a row, to the same side
	 */
	public TurnRateEstimator(double thresholdDegS, int confirmations) {
		this.thresholdRadS = Math.toRadians(thresholdDegS);
		this.confirmations = confirmations;
	}

	/**
	 * Takes one sample of a drone and returns the turn rate to predict it with: radians per second, positive to the
	 * right (clockwise seen from above, like the course), or 0 for a straight line.
	 *
	 * @param timestamp the message's time
	 * @param vn        ground velocity towards north, m/s
	 * @param ve        ground velocity towards east, m/s
	 */
	public double update(int droneId, Instant timestamp, double vn, double ve) {
		if (Math.hypot(vn, ve) < ConflictDetector.MIN_PREDICTION_SPEED || timestamp == null) {
			histories.remove(droneId);
			return 0;
		}
		double course = Math.atan2(ve, vn);
		History history = histories.get(droneId);
		if (history == null) {
			histories.put(droneId, new History(timestamp, course));
			return 0;
		}
		Duration gap = Duration.between(history.timestamp, timestamp);
		if (gap.isZero() || gap.isNegative()) {
			return history.rate(); // the same message again
		}
		if (gap.compareTo(MAX_GAP) > 0) {
			histories.put(droneId, new History(timestamp, course));
			return 0;
		}
		double raw = wrap(course - history.course) / (gap.toNanos() / 1e9);
		history.smoothed = history.samples == 0 ? raw : SMOOTHING * raw + (1 - SMOOTHING) * history.smoothed;
		history.samples++;
		history.timestamp = timestamp;
		history.course = course;
		int side = Math.abs(history.smoothed) > thresholdRadS ? (int) Math.signum(history.smoothed) : 0;
		history.inRow = side != 0 && side == history.side ? history.inRow + 1 : (side != 0 ? 1 : 0);
		history.side = side;
		return history.rate();
	}

	/** Forgets every drone not in ids: one that is not predicted now starts again from nothing. */
	public void retain(Set<Integer> ids) {
		histories.keySet().retainAll(ids);
	}

	/** Angle wrapped to [-π, π). */
	static double wrap(double radians) {
		double wrapped = (radians + Math.PI) % (2 * Math.PI);
		if (wrapped < 0) {
			wrapped += 2 * Math.PI;
		}
		return wrapped - Math.PI;
	}

	private final class History {

		Instant timestamp;
		double course;
		double smoothed;
		int samples;
		/** Samples in a row with the smoothed rate above the threshold to the same side. */
		int inRow;
		int side;

		History(Instant timestamp, double course) {
			this.timestamp = timestamp;
			this.course = course;
		}

		double rate() {
			return inRow >= confirmations ? smoothed : 0;
		}

	}

}
