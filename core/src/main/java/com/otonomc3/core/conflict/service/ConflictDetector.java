package com.otonomc3.core.conflict.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.alarm.rule.DronePair;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.conflict.dto.ConflictPointDto;
import com.otonomc3.core.conflict.service.ConflictGeometry.ClosestApproach;
import com.otonomc3.core.conflict.service.ConflictGeometry.Relative;
import com.otonomc3.core.conflict.service.ConflictGeometry.Track;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.geofence.service.GeofenceChecker;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Predicts every pair of airborne drones otonom.conflict.lookahead ahead (docs/design/carpisma-uyarisi.md,
 * sections 3 and 4.6). In memory, no database: 10 drones are 45 pairs.
 *
 * <p>Which drones: ONLINE (old data never raises anything), airborne ({@link FlightPhaseResolver#isAirborne},
 * so a fleet side by side on the runway is quiet), with a known position and altMsl (altRel refers to each
 * drone's own home). A drone without altMsl is logged once until it has one again.
 *
 * <p>Each drone's track: the position moved forward by its data's age at its velocity, so two messages of
 * different moments are compared at the same moment. The horizontal velocity is the NED ground velocity
 * (velocity.vn / ve) when known, else ground speed along the heading (which misses the wind's crab angle);
 * below {@link #MIN_PREDICTION_SPEED} it counts as 0. The vertical one is -velocity.vd, else climbRate, else 0.
 * When either drone of a pair has no horizontal velocity at all, only the distance now is checked. Only a vertical
 * speed held over two samples is carried on ({@link VerticalRateEstimator}, section 3.8).
 *
 * <p>Turns (section 3.6, otonom.conflict.turn-prediction): every evaluation feeds each predicted drone's course to a
 * {@link TurnRateEstimator}. A drone whose gated turn rate is not 0 is predicted along an arc for at most
 * turn-limit-deg, then straight on, and its pairs are sampled ({@link ConflictGeometry#path}) instead of solved in
 * straight lines; when no drone of a pair turns, nothing changes. The release level (which keeps an active alarm) is
 * then the higher of the arc's and the straight line's: an alarm clears only when both predictions say safe. The estimator is updated only by {@link #tracks},
 * which the alarm evaluation calls once a second.
 */
@Slf4j
@Component
public class ConflictDetector {

	/** Below this horizontal speed (m/s) the velocity counts as 0, as in the geofence prediction. */
	public static final double MIN_PREDICTION_SPEED = GeofenceChecker.MIN_PREDICTION_SPEED;

	private final ConflictProperties properties;
	/** Drones logged as airborne without altMsl, until they have one again. */
	private final Set<Integer> unknownAltitude = ConcurrentHashMap.newKeySet();
	private final TurnRateEstimator turns;
	private final VerticalRateEstimator climbs = new VerticalRateEstimator();

	public ConflictDetector(ConflictProperties properties) {
		this.properties = properties;
		this.turns = new TurnRateEstimator(properties.turnRateDegS(), properties.turnConfirmations());
	}

	/**
	 * The tracks of the drones that can be checked, by drone id; the others are left out. With the turn prediction on,
	 * each one's course goes to the turn rate estimator first (call once per evaluation).
	 */
	public Map<Integer, Track> tracks(List<DroneLiveState> states) {
		Map<Integer, Track> tracks = new LinkedHashMap<>();
		Set<Integer> turnSampled = new HashSet<>();
		for (DroneLiveState state : states) {
			if (state.linkStatus() != LinkStatus.ONLINE || !FlightPhaseResolver.isAirborne(state.message())) {
				continue;
			}
			TelemetryMessageDto.Position position = state.message().position();
			if (position == null || position.lat() == null || position.lon() == null) {
				continue;
			}
			if (position.altMsl() == null) {
				if (unknownAltitude.add(state.droneId())) {
					log.warn("Drone {} is airborne without altMsl: its pairs are not checked for collision risk",
							state.droneId());
				}
				continue;
			}
			unknownAltitude.remove(state.droneId());
			Track track = atMessage(state);
			if (properties.turnPrediction() && track.velocityKnown()) {
				turnSampled.add(state.droneId());
				double rate = turns.update(state.droneId(), state.message().timestamp(), track.vn(), track.ve());
				if (rate != 0) {
					track = track.turning(rate, Math.toRadians(properties.turnLimitDeg()));
				}
			}
			track = track.climbing(climbs.update(state.droneId(), state.message().timestamp(), track.vUp()));
			tracks.put(state.droneId(), track.after(ageS(state)));
		}
		turns.retain(turnSampled);
		climbs.retain(tracks.keySet());
		return tracks;
	}

	/** The drone's straight track at the evaluation time; position and altMsl must be known. */
	public static Track track(DroneLiveState state) {
		return atMessage(state).after(ageS(state));
	}

	private static double ageS(DroneLiveState state) {
		return state.age() == null || state.age().isNegative() ? 0 : state.age().toMillis() / 1000.0;
	}

	/** The drone's straight track at its message's time. */
	private static Track atMessage(DroneLiveState state) {
		TelemetryMessageDto message = state.message();
		TelemetryMessageDto.Position position = message.position();
		TelemetryMessageDto.Velocity velocity = message.velocity();
		double north = 0;
		double east = 0;
		boolean known = false;
		if (velocity != null && velocity.vn() != null && velocity.ve() != null) {
			north = velocity.vn();
			east = velocity.ve();
			known = true;
		} else if (velocity != null && velocity.groundSpeed() != null && position.heading() != null) {
			double heading = Math.toRadians(position.heading());
			north = velocity.groundSpeed() * Math.cos(heading);
			east = velocity.groundSpeed() * Math.sin(heading);
			known = true;
		}
		if (Math.hypot(north, east) < MIN_PREDICTION_SPEED) {
			north = 0;
			east = 0;
		}
		double up = 0;
		if (velocity != null && velocity.vd() != null) {
			up = -velocity.vd();
		} else if (velocity != null && velocity.climbRate() != null) {
			up = velocity.climbRate();
		}
		return new Track(position.lat(), position.lon(), position.altMsl(), north, east, up, known);
	}

	/** Every pair of these tracks that is near enough to matter, the smaller id first. */
	public Map<DronePair, ConflictAssessment> assess(Map<Integer, Track> tracks, Instant now) {
		List<Integer> ids = new ArrayList<>(tracks.keySet());
		ids.sort(null);
		Map<DronePair, ConflictAssessment> result = new HashMap<>();
		for (int i = 0; i < ids.size(); i++) {
			for (int j = i + 1; j < ids.size(); j++) {
				DronePair pair = new DronePair(ids.get(i), ids.get(j));
				assess(pair, tracks.get(pair.low()), tracks.get(pair.high()), now)
						.ifPresent(assessment -> result.put(pair, assessment));
			}
		}
		return result;
	}

	/**
	 * The pair's closest approach and level; empty when it is too far apart to enter even the widened warn
	 * cylinder within the lookahead (warn radius x release factor + both speeds x lookahead).
	 */
	public Optional<ConflictAssessment> assess(DronePair pair, Track low, Track high, Instant now) {
		double horizon = properties.lookaheadS();
		Relative relative = ConflictGeometry.relative(low, high);
		boolean predicted = low.velocityKnown() && high.velocityKnown();
		if (!predicted) {
			relative = relative.still();
		}
		double reach = properties.warnHorizontalM() * properties.releaseFactor()
				+ (predicted ? (low.horizontalSpeed() + high.horizontalSpeed()) * horizon : 0);
		if (relative.horizontalDistance() > reach) {
			return Optional.empty();
		}
		ClosestApproach cpa;
		Levels levels;
		Relative straight = relative;
		Separation straightLine = (radius, halfHeight) -> ConflictGeometry.lossOfSeparation(straight, radius, halfHeight,
				horizon);
		ConflictLevel release = levels(straightLine, properties.releaseFactor()).level();
		if (predicted && (low.isTurning() || high.isTurning())) {
			ConflictGeometry.Path path = ConflictGeometry.path(low, high, horizon);
			Separation arc = (radius, halfHeight) -> ConflictGeometry.lossOfSeparation(path, radius, halfHeight);
			cpa = ConflictGeometry.closestApproach(path);
			levels = levels(arc, 1);
			// An active alarm is kept while either prediction still sees the risk: it clears only when both say safe.
			ConflictLevel arcRelease = levels(arc, properties.releaseFactor()).level();
			release = arcRelease.atLeast(release) ? arcRelease : release;
		} else {
			cpa = ConflictGeometry.closestApproach(straight, horizon);
			levels = levels(straightLine, 1);
		}
		double t = predicted ? cpa.tCpaS() : 0;
		return Optional.of(new ConflictAssessment(pair, now, relative.horizontalDistance(),
				relative.verticalDistance(), t, cpa.horizontalM(), cpa.verticalM(), point(low.after(t)),
				point(high.after(t)), boxed(levels.warning()), boxed(levels.critical()), levels.level(),
				release, predicted));
	}

	/** The first time a cylinder (horizontal radius, vertical half height) is entered within the lookahead. */
	@FunctionalInterface
	private interface Separation {
		OptionalDouble lost(double radiusM, double halfHeightM);
	}

	/** The level by the thresholds times factor (1, or the release factor); the critical time is capped at the lookahead. */
	private Levels levels(Separation separation, double factor) {
		double horizon = properties.lookaheadS();
		OptionalDouble warning = separation.lost(properties.warnHorizontalM() * factor,
				properties.warnVerticalM() * factor);
		OptionalDouble critical = separation.lost(properties.criticalHorizontalM() * factor,
				properties.criticalVerticalM() * factor);
		double criticalTime = Math.min(properties.criticalTimeS() * factor, horizon);
		ConflictLevel level = critical.isPresent() && critical.getAsDouble() <= criticalTime ? ConflictLevel.CRITICAL
				: warning.isPresent() ? ConflictLevel.WARNING : ConflictLevel.NONE;
		return new Levels(warning, critical, level);
	}

	private static ConflictPointDto point(Track track) {
		return new ConflictPointDto(track.lat(), track.lon(), track.altMsl());
	}

	private static Double boxed(OptionalDouble value) {
		return value.isPresent() ? value.getAsDouble() : null;
	}

	private record Levels(OptionalDouble warning, OptionalDouble critical, ConflictLevel level) {
	}

}
