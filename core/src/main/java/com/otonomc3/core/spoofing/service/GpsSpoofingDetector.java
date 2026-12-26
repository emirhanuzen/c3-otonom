package com.otonomc3.core.spoofing.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.config.GpsSpoofingProperties;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.stereotype.Component;

/**
 * Looks for the symptoms of GPS spoofing on airborne drones (docs/design/gps-sahteciligi.md, section 3) and keeps,
 * per drone, what it needs between two evaluations: the previous raw GPS position, the GPS/barometric altitude
 * difference at take-off, the timers of the continuous symptoms and a short window of satellite counts.
 *
 * <p>{@link #evaluate} is called by GpsSpoofingRule from the alarm evaluation, which never runs concurrently, only
 * for ONLINE drones; a drone that is not airborne is forgotten. {@link #current} gives the last assessment to the
 * live drone state on another thread.
 *
 * <p>A symptom counts for otonom.gps-spoofing.symptom-hold after it was last seen. One symptom makes a WARNING,
 * critical-symptoms of them (at least 2) a CRITICAL. Unknown (null) values never show a symptom.
 */
@Component
public class GpsSpoofingDetector {

	private static final Locale TR = Locale.forLanguageTag("tr-TR");
	private static final double EARTH_RADIUS_M = 6_371_000;
	/** GPS_FIX_TYPE_3D_FIX: the satellite counts and HDOPs of a weaker fix are a GPS loss, not a spoofer. */
	private static final int FIX_3D = 3;

	private final GpsSpoofingProperties properties;
	/** Only touched by evaluate() (the alarm evaluation's thread). */
	private final Map<Integer, Track> tracks = new ConcurrentHashMap<>();
	/** The last assessment of each drone with a symptom; read by the live state on other threads. */
	private final Map<Integer, GpsSpoofingAssessment> latest = new ConcurrentHashMap<>();

	public GpsSpoofingDetector(GpsSpoofingProperties properties) {
		this.properties = properties;
	}

	/**
	 * Assesses the newest message of a drone whose link is ONLINE.
	 *
	 * @param now the evaluation's time; the symptoms' durations and holds are measured with it, the distance between
	 *            two positions with the messages' own timestamps
	 * @return the symptoms that count now, empty when none does, when the drone is not airborne or the detection is off
	 */
	public Optional<GpsSpoofingAssessment> evaluate(int droneId, TelemetryMessageDto message, Instant now) {
		if (!properties.enabled() || !FlightPhaseResolver.isAirborne(message)) {
			forget(droneId);
			return Optional.empty();
		}
		Track track = tracks.computeIfAbsent(droneId, id -> new Track());
		EnumMap<GpsSpoofSymptom, String> found = new EnumMap<>(GpsSpoofSymptom.class);
		put(found, GpsSpoofSymptom.POSITION_JUMP, positionJump(track, message));
		put(found, GpsSpoofSymptom.SPEED_MISMATCH, speedMismatch(track, message, now));
		put(found, GpsSpoofSymptom.ALTITUDE_DIVERGENCE, altitudeDivergence(track, message, now));
		put(found, GpsSpoofSymptom.EKF_REJECTION, ekfRejection(track, message, now));
		put(found, GpsSpoofSymptom.SATELLITE_ANOMALY, satelliteAnomaly(track, message, now));
		found.forEach((symptom, text) -> track.seen.put(symptom, new Seen(now, text)));

		List<GpsSpoofingAssessment.Finding> findings = new ArrayList<>();
		Iterator<Map.Entry<GpsSpoofSymptom, Seen>> iterator = track.seen.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<GpsSpoofSymptom, Seen> entry = iterator.next();
			Duration since = Duration.between(entry.getValue().at(), now);
			if (since.compareTo(properties.symptomHold()) >= 0) {
				iterator.remove();
				continue;
			}
			String text = entry.getValue().text();
			if (!since.isZero()) {
				text += String.format(TR, " · %d sn önce", Math.max(1, Math.round(since.toMillis() / 1000.0)));
			}
			findings.add(new GpsSpoofingAssessment.Finding(entry.getKey(), text));
		}
		if (findings.isEmpty()) {
			latest.remove(droneId);
			return Optional.empty();
		}
		AlarmSeverity level = findings.size() >= properties.criticalSymptoms() ? AlarmSeverity.CRITICAL
				: AlarmSeverity.WARNING;
		GpsSpoofingAssessment assessment = new GpsSpoofingAssessment(level, findings);
		latest.put(droneId, assessment);
		return Optional.of(assessment);
	}

	/** The last assessment of a drone with a symptom; empty when none counted at its last evaluation. */
	public Optional<GpsSpoofingAssessment> current(int droneId) {
		return Optional.ofNullable(latest.get(droneId));
	}

	/** Forgets everything about a drone: its next airborne evaluation starts afresh (new take-off baseline). */
	public void forget(int droneId) {
		tracks.remove(droneId);
		latest.remove(droneId);
	}

	// --- Symptoms (each returns the finding's text, or null when not seen now) ------------------------------------

	/** 1: the raw GPS position moved more than speed x dt x jump-speed-factor + jump-tolerance-m. */
	private String positionJump(Track track, TelemetryMessageDto message) {
		TelemetryMessageDto.Gps gps = message.gps();
		Instant timestamp = message.timestamp();
		if (gps == null || gps.lat() == null || gps.lon() == null || timestamp == null) {
			track.lastFix = null;
			return null;
		}
		Fix previous = track.lastFix;
		if (previous != null && !timestamp.isAfter(previous.timestamp())) {
			return null; // the same message again (or an older one): nothing new to compare
		}
		track.lastFix = new Fix(timestamp, gps.lat(), gps.lon());
		if (previous == null) {
			return null;
		}
		Duration dt = Duration.between(previous.timestamp(), timestamp);
		Double speed = max(gps.groundSpeed(), message.velocity() == null ? null : message.velocity().groundSpeed());
		if (dt.compareTo(properties.maxSampleGap()) > 0 || speed == null) {
			return null;
		}
		double seconds = dt.toNanos() / 1e9;
		double moved = distanceM(previous.lat(), previous.lon(), gps.lat(), gps.lon());
		double allowed = speed * seconds * properties.jumpSpeedFactor() + properties.jumpToleranceM();
		if (moved <= allowed) {
			return null;
		}
		return String.format(TR, "%s: %.0f m / %.1f sn (en fazla %.0f m)", GpsSpoofSymptom.POSITION_JUMP.label(),
				moved, seconds, allowed);
	}

	/** 2: |GPS ground speed - airspeed| minus the wind (estimate, at most max-wind-ms) above speed-tolerance-ms. */
	private String speedMismatch(Track track, TelemetryMessageDto message, Instant now) {
		TelemetryMessageDto.Velocity velocity = message.velocity();
		Double gpsSpeed = message.gps() == null ? null : message.gps().groundSpeed();
		Double ground = gpsSpeed != null ? gpsSpeed : velocity == null ? null : velocity.groundSpeed();
		Double air = velocity == null ? null : velocity.airSpeed();
		if (ground == null || air == null) {
			track.speed.reset();
			return null;
		}
		Double estimate = message.wind() == null ? null : message.wind().speed();
		double wind = estimate == null ? properties.maxWindMs() : Math.min(Math.abs(estimate), properties.maxWindMs());
		double excess = Math.abs(ground - air) - wind;
		double tolerance = properties.speedToleranceMs();
		if (!track.speed.update(excess > tolerance, excess > tolerance * properties.releaseFactor(), now,
				properties.speedDuration())) {
			return null;
		}
		return String.format(TR, "%s: yer %.1f m/s, hava %.1f m/s, rüzgâr %.1f m/s", GpsSpoofSymptom.SPEED_MISMATCH.label(),
				ground, air, wind);
	}

	/** 3: gps.altMsl - position.altMsl moved more than altitude-divergence-m from its value at take-off. */
	private String altitudeDivergence(Track track, TelemetryMessageDto message, Instant now) {
		Double gpsAlt = message.gps() == null ? null : message.gps().altMsl();
		Double baroAlt = message.position() == null ? null : message.position().altMsl();
		if (gpsAlt == null || baroAlt == null) {
			track.altitude.reset();
			return null;
		}
		double difference = gpsAlt - baroAlt;
		if (track.altitudeBaseline == null) {
			track.altitudeBaseline = difference;
		}
		double change = difference - track.altitudeBaseline;
		double threshold = properties.altitudeDivergenceM();
		if (!track.altitude.update(Math.abs(change) > threshold,
				Math.abs(change) > threshold * properties.releaseFactor(), now, properties.altitudeDuration())) {
			return null;
		}
		return String.format(TR, "%s: GPS %.0f m, barometrik %.0f m (kalkıştan beri %+.0f m)",
				GpsSpoofSymptom.ALTITUDE_DIVERGENCE.label(), gpsAlt, baroAlt, change);
	}

	/** 4: the EKF's GPS glitching flag, or max(velocity, horizontal position test ratio) at or above ekf-variance. */
	private String ekfRejection(Track track, TelemetryMessageDto message, Instant now) {
		TelemetryMessageDto.Ekf ekf = message.ekf();
		Boolean glitching = ekf == null ? null : ekf.gpsGlitching();
		Double variance = ekf == null ? null : max(ekf.velocityVariance(), ekf.posHorizVariance());
		if (glitching == null && variance == null) {
			track.ekf.reset();
			return null;
		}
		boolean flagged = Boolean.TRUE.equals(glitching);
		double threshold = properties.ekfVariance();
		boolean raise = flagged || (variance != null && variance >= threshold);
		boolean hold = flagged || (variance != null && variance >= threshold * properties.releaseFactor());
		if (!track.ekf.update(raise, hold, now, properties.ekfDuration())) {
			return null;
		}
		String label = GpsSpoofSymptom.EKF_REJECTION.label();
		String ratio = variance == null ? "" : String.format(TR, "varyans %.2f", variance);
		if (flagged) {
			return label + ": GPS hatası bayrağı" + (ratio.isEmpty() ? "" : ", " + ratio);
		}
		return String.format(TR, "%s: %s (en fazla %.2f)", label, ratio, threshold);
	}

	/** 5: within satellite-window, the satellite count changed by satellite-jump or the HDOP by hdop-jump. */
	private String satelliteAnomaly(Track track, TelemetryMessageDto message, Instant now) {
		TelemetryMessageDto.Gps gps = message.gps();
		Instant oldest = now.minus(properties.satelliteWindow());
		while (!track.window.isEmpty() && track.window.peekFirst().at().isBefore(oldest)) {
			track.window.removeFirst();
		}
		if (gps != null && gps.fixType() != null && gps.fixType() >= FIX_3D
				&& (gps.satellites() != null || gps.hdop() != null)) {
			track.window.addLast(new GpsSample(now, gps.satellites(), gps.hdop()));
		}
		Integer minSats = null;
		Integer maxSats = null;
		Double minHdop = null;
		Double maxHdop = null;
		for (GpsSample sample : track.window) {
			if (sample.satellites() != null) {
				minSats = minSats == null ? sample.satellites() : Math.min(minSats, sample.satellites());
				maxSats = maxSats == null ? sample.satellites() : Math.max(maxSats, sample.satellites());
			}
			if (sample.hdop() != null) {
				minHdop = minHdop == null ? sample.hdop() : Math.min(minHdop, sample.hdop());
				maxHdop = maxHdop == null ? sample.hdop() : Math.max(maxHdop, sample.hdop());
			}
		}
		List<String> parts = new ArrayList<>(2);
		long seconds = properties.satelliteWindow().toSeconds();
		if (minSats != null && maxSats - minSats >= properties.satelliteJump()) {
			parts.add(String.format(TR, "uydu sayısı %d sn içinde %d ile %d arası", seconds, minSats, maxSats));
		}
		if (minHdop != null && maxHdop - minHdop >= properties.hdopJump()) {
			parts.add(String.format(TR, "HDOP %d sn içinde %.1f ile %.1f arası", seconds, minHdop, maxHdop));
		}
		return parts.isEmpty() ? null : GpsSpoofSymptom.SATELLITE_ANOMALY.label() + ": " + String.join(", ", parts);
	}

	// --- Helpers -------------------------------------------------------------------------------------------------

	private static void put(Map<GpsSpoofSymptom, String> found, GpsSpoofSymptom symptom, String text) {
		if (text != null) {
			found.put(symptom, text);
		}
	}

	/** The larger known value; null when both are unknown. */
	private static Double max(Double a, Double b) {
		if (a == null) {
			return b;
		}
		return b == null ? a : Math.max(a, b);
	}

	/** Great-circle distance (haversine), metres. */
	static double distanceM(double lat1, double lon1, double lat2, double lon2) {
		double dLat = Math.toRadians(lat2 - lat1);
		double dLon = Math.toRadians(lon2 - lon1);
		double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1))
				* Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
		return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(a)));
	}

	/** What the detector keeps about one airborne drone. */
	private static final class Track {

		Fix lastFix;
		/** gps.altMsl - position.altMsl at the first evaluation with both known since take-off. */
		Double altitudeBaseline;
		final Sustained speed = new Sustained();
		final Sustained altitude = new Sustained();
		final Sustained ekf = new Sustained();
		final Deque<GpsSample> window = new ArrayDeque<>();
		/** When each symptom was last seen, with its text then. */
		final EnumMap<GpsSpoofSymptom, Seen> seen = new EnumMap<>(GpsSpoofSymptom.class);

	}

	/**
	 * A continuous symptom with a raise duration and a release threshold: it goes on once the raise condition held
	 * for the duration, and stays on while the (lower) release condition holds.
	 */
	static final class Sustained {

		private Instant since;
		private boolean on;

		/** @return whether the symptom is on now */
		boolean update(boolean raise, boolean release, Instant now, Duration duration) {
			if (on) {
				if (release) {
					return true;
				}
				reset();
			}
			if (!raise) {
				since = null;
				return false;
			}
			if (since == null) {
				since = now;
			}
			on = Duration.between(since, now).compareTo(duration) >= 0;
			return on;
		}

		void reset() {
			since = null;
			on = false;
		}

	}

	private record Fix(Instant timestamp, double lat, double lon) {
	}

	private record GpsSample(Instant at, Integer satellites, Double hdop) {
	}

	private record Seen(Instant at, String text) {
	}

}
