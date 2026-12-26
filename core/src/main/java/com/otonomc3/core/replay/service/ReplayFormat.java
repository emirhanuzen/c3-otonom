package com.otonomc3.core.replay.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.otonomc3.core.replay.dto.ReplayDroneTrackDto;
import com.otonomc3.core.replay.persistence.ReplayRepository.SampleRow;

/** Turns sampled rows into the columns of a track response, with fixed decimals (3.4). */
final class ReplayFormat {

	private ReplayFormat() {
	}

	/**
	 * @param from  the response's start; t is counted from it in milliseconds
	 * @param modes the response's mode names in order of first use, shared by all drones; extended here
	 */
	static ReplayDroneTrackDto columns(int droneId, List<SampleRow> samples, Instant from, Map<String, Integer> modes) {
		int n = samples.size();
		List<Long> t = new ArrayList<>(n);
		List<Double> lat = new ArrayList<>(n);
		List<Double> lon = new ArrayList<>(n);
		List<Double> altMsl = new ArrayList<>(n);
		List<Double> altRel = new ArrayList<>(n);
		List<Double> heading = new ArrayList<>(n);
		List<Double> groundSpeed = new ArrayList<>(n);
		List<Double> vn = new ArrayList<>(n);
		List<Double> ve = new ArrayList<>(n);
		List<Double> vd = new ArrayList<>(n);
		List<Double> roll = new ArrayList<>(n);
		List<Double> pitch = new ArrayList<>(n);
		List<Integer> mode = new ArrayList<>(n);
		List<Boolean> armed = new ArrayList<>(n);
		List<Integer> battery = new ArrayList<>(n);
		List<Integer> missionSeq = new ArrayList<>(n);
		List<Boolean> late = new ArrayList<>(n);
		for (SampleRow sample : samples) {
			t.add(Duration.between(from, sample.ts()).toMillis());
			lat.add(round(sample.lat(), 6));
			lon.add(round(sample.lon(), 6));
			altMsl.add(round(sample.altMsl(), 1));
			altRel.add(round(sample.altRel(), 1));
			heading.add(round(sample.heading(), 1));
			groundSpeed.add(round(sample.groundSpeed(), 1));
			vn.add(round(sample.vn(), 1));
			ve.add(round(sample.ve(), 1));
			vd.add(round(sample.vd(), 1));
			roll.add(round(sample.roll(), 1));
			pitch.add(round(sample.pitch(), 1));
			mode.add(sample.mode() == null ? null : modes.computeIfAbsent(sample.mode(), name -> modes.size()));
			armed.add(sample.armed());
			battery.add(sample.battery());
			missionSeq.add(sample.missionSeq());
			late.add(sample.late());
		}
		return new ReplayDroneTrackDto(droneId, t, lat, lon, altMsl, altRel, heading, groundSpeed, vn, ve, vd, roll,
				pitch, mode, armed, battery, missionSeq, late);
	}

	static Double round(Double value, int decimals) {
		if (value == null || value.isNaN() || value.isInfinite()) {
			return null;
		}
		double scale = Math.pow(10, decimals);
		return Math.round(value * scale) / scale;
	}

	/** "2 Hz", "0,2 Hz". */
	static String hz(double hz) {
		String text = hz == Math.rint(hz) ? Long.toString((long) hz) : Double.toString(hz).replace('.', ',');
		return text + " Hz";
	}

}
