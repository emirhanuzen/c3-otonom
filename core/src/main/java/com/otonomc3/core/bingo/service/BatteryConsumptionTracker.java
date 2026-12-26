package com.otonomc3.core.bingo.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.config.BingoProperties;
import org.springframework.stereotype.Component;

/**
 * Measures how fast each drone's battery percentage falls (%/min) over a sliding window of
 * otonom.bingo.consumption-window, from the samples BingoRule records while the drone is in the air.
 *
 * <p>The rate is the fall from the oldest to the newest sample in the window; it counts as measured once the
 * samples span otonom.bingo.min-measurement. A percentage that goes up (the battery was reset or swapped)
 * starts the window again, as does a landing ({@link #forget}). The percentage is an integer, so a window of
 * 60 s is off by at most 1 %/min.
 */
@Component
public class BatteryConsumptionTracker {

	private static final double SECONDS_PER_MINUTE = 60;

	private final Duration window;
	private final Duration minMeasurement;

	/** droneId -> its samples, oldest first; each deque is only touched while holding it. */
	private final Map<Integer, Deque<Sample>> samples = new ConcurrentHashMap<>();

	public BatteryConsumptionTracker(BingoProperties properties) {
		this.window = properties.consumptionWindow();
		this.minMeasurement = properties.minMeasurement();
	}

	/** Adds a sample; one not after the newest (the same telemetry message read again) is ignored. */
	public void record(int droneId, Instant at, int percent) {
		Deque<Sample> deque = samples.computeIfAbsent(droneId, id -> new ArrayDeque<>());
		synchronized (deque) {
			Sample newest = deque.peekLast();
			if (newest != null && !at.isAfter(newest.at())) {
				return;
			}
			if (newest != null && percent > newest.percent()) {
				deque.clear();
			}
			deque.addLast(new Sample(at, percent));
			Instant start = at.minus(window);
			while (deque.size() > 1 && deque.peekFirst().at().isBefore(start)) {
				deque.pollFirst();
			}
		}
	}

	/** The drone is on the ground: its next flight measures from scratch. */
	public void forget(int droneId) {
		samples.remove(droneId);
	}

	/** %/min over the window; empty while it spans less than min-measurement. Never negative. */
	public OptionalDouble measuredRate(int droneId) {
		Deque<Sample> deque = samples.get(droneId);
		if (deque == null) {
			return OptionalDouble.empty();
		}
		synchronized (deque) {
			Sample oldest = deque.peekFirst();
			Sample newest = deque.peekLast();
			if (oldest == null || oldest == newest) {
				return OptionalDouble.empty();
			}
			Duration span = Duration.between(oldest.at(), newest.at());
			if (span.compareTo(minMeasurement) < 0 || span.isZero()) {
				return OptionalDouble.empty();
			}
			double minutes = span.toMillis() / 1000.0 / SECONDS_PER_MINUTE;
			return OptionalDouble.of(Math.max(0, oldest.percent() - newest.percent()) / minutes);
		}
	}

	private record Sample(Instant at, int percent) {
	}

}
