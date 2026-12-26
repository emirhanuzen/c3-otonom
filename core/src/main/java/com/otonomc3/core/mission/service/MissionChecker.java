package com.otonomc3.core.mission.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.LinkedHashSet;
import java.util.stream.Collectors;

import com.otonomc3.core.bingo.service.ReturnBatteryEstimator;
import com.otonomc3.core.config.MissionProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.mission.dto.MissionLegDto;
import com.otonomc3.core.mission.dto.MissionRangeDto;
import com.otonomc3.core.mission.dto.MissionValidationDto;
import com.otonomc3.core.mission.dto.MissionWarningDto;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.dto.MissionWaypointZoneDto;
import com.otonomc3.core.route.service.LegCheck;
import com.otonomc3.core.route.service.RouteBlockedException;
import com.otonomc3.core.route.service.RoutePlan;
import com.otonomc3.core.route.service.RoutePlanner;
import com.otonomc3.core.route.service.RouteService;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.stereotype.Service;

/**
 * Checks missions against the effective no-fly zones with the route planner's obstacles: each
 * zone within otonom.route.corridor-m of a leg, widened by otonom.route.clearance-m
 * ({@link RoutePlanner#checkLeg}). Autofix adds the planner's detours ({@link RoutePlanner#plan})
 * to the blocked legs and, when asked, smooths the sharp corners ({@link MissionGeometry}).
 *
 * <p>Turns sharper than otonom.mission.sharp-turn-deg are warnings: they do not block the mission,
 * but the plane will overshoot them and leave the planned line for a while. So is a mission whose
 * length plus the way home needs more battery than the drone has ({@link #range}).
 */
@Service
public class MissionChecker {

	/** The battery assumed for a mission validated without a drone, or with an unknown battery. */
	static final int FULL_BATTERY_PERCENT = 100;
	/** Decimal comma in the operator's texts ("18,4 km"). */
	private static final Locale TURKISH = Locale.forLanguageTag("tr-TR");

	private final RoutePlanner planner;
	private final RouteService routeService;
	private final MissionProperties properties;
	private final ReturnBatteryEstimator returnEstimator;

	public MissionChecker(RoutePlanner planner, RouteService routeService, MissionProperties properties,
			ReturnBatteryEstimator returnEstimator) {
		this.planner = planner;
		this.routeService = routeService;
		this.properties = properties;
		this.returnEstimator = returnEstimator;
	}

	/** "3. noktada keskin dönüş (150°): sapma beklenir" for every turn sharper than sharp-turn-deg. */
	public List<MissionWarningDto> warnings(List<MissionWaypointDto> waypoints, boolean loop) {
		return MissionGeometry.sharpTurns(waypoints, loop, properties.sharpTurnDeg()).stream()
				.map(turn -> new MissionWarningDto(turn.index(), Math.round(turn.degrees() * 10) / 10.0,
						String.format(Locale.ROOT, "%d. noktada keskin dönüş (%.0f°): sapma beklenir", turn.index() + 1,
								turn.degrees())))
				.toList();
	}

	/**
	 * The legs, in this order: from the drone's position to the first waypoint (only when a drone
	 * is given), between consecutive waypoints, and for a loop from the last waypoint back to the first.
	 *
	 * @param drone null: the leg from the drone is left out
	 * @throws RouteBlockedException NO_POSITION when the drone's position is unknown
	 */
	public MissionValidationDto validate(List<MissionWaypointDto> waypoints, boolean loop, DroneLiveState drone) {
		List<MissionLegDto> legs = new ArrayList<>();
		/** waypoint index -> the zones around it, in the order the legs found them. */
		TreeMap<Integer, LinkedHashSet<String>> inZone = new TreeMap<>();
		MissionWaypointDto first = waypoints.getFirst();
		if (drone != null) {
			double[] position = position(drone);
			LegCheck check = check(position[0], position[1], first);
			addZones(inZone, 0, check.aroundTarget());
			legs.add(new MissionLegDto(null, 0, check.blocked(), check.crossedZones()));
		}
		for (int[] leg : missionLegs(waypoints.size(), loop)) {
			MissionWaypointDto from = waypoints.get(leg[0]);
			LegCheck check = check(from.lat(), from.lon(), waypoints.get(leg[1]));
			addZones(inZone, leg[0], check.aroundStart());
			addZones(inZone, leg[1], check.aroundTarget());
			legs.add(new MissionLegDto(leg[0], leg[1], check.blocked(), check.crossedZones()));
		}
		boolean ok = inZone.isEmpty() && legs.stream().noneMatch(MissionLegDto::blocked);
		List<MissionWaypointZoneDto> zones = inZone.entrySet().stream()
				.map(entry -> new MissionWaypointZoneDto(entry.getKey(), List.copyOf(entry.getValue())))
				.toList();
		return new MissionValidationDto(ok, legs, List.copyOf(inZone.keySet()), zones, warnings(waypoints, loop),
				range(waypoints, loop, drone));
	}

	/**
	 * Whether the battery covers the mission and the way home, with the bingo estimate's settings: the drone to
	 * the first waypoint (with a drone), the legs (one lap of a loop), and from the end (the first waypoint of a
	 * loop) straight to the drone's home, at otonom.bingo.cruise-speed-ms with the drone's measured consumption
	 * or the default one, plus the landing reserve and the safety margin. Without a drone, or with one whose
	 * home is unknown, the first waypoint stands in for the home; without a known battery 100 % is assumed.
	 * Never blocks the mission.
	 */
	MissionRangeDto range(List<MissionWaypointDto> waypoints, boolean loop, DroneLiveState drone) {
		MissionWaypointDto first = waypoints.getFirst();
		double distance = 0;
		if (drone != null) {
			double[] position = position(drone);
			distance += ReturnBatteryEstimator.distanceM(position[0], position[1], first.lat(), first.lon());
		}
		for (int[] leg : missionLegs(waypoints.size(), loop)) {
			MissionWaypointDto from = waypoints.get(leg[0]);
			MissionWaypointDto to = waypoints.get(leg[1]);
			distance += ReturnBatteryEstimator.distanceM(from.lat(), from.lon(), to.lat(), to.lon());
		}
		MissionWaypointDto end = loop ? first : waypoints.getLast();
		Optional<double[]> home = drone == null ? Optional.empty() : returnEstimator.home(drone);
		double[] target = home.orElse(new double[] { first.lat(), first.lon() });
		distance += ReturnBatteryEstimator.distanceM(end.lat(), end.lon(), target[0], target[1]);

		Integer battery = drone == null || drone.message().battery() == null ? null
				: drone.message().battery().percent();
		int available = battery == null ? FULL_BATTERY_PERCENT : battery;
		double consumption = drone == null ? returnEstimator.defaultConsumption()
				: returnEstimator.consumption(drone.droneId());
		int required = returnEstimator.requiredPercent(distance, returnEstimator.cruiseSpeed(), consumption);
		boolean exceeds = required > available;
		String message = exceeds ? String.format(TURKISH, "Görev + dönüş batarya menzilini aşıyor: %%%d gerekli, "
				+ "%%%d var (%.1f km)", required, available, distance / 1000) : null;
		return new MissionRangeDto(Math.round(distance), required, available, exceeds, message, home.isEmpty());
	}

	private static void addZones(Map<Integer, LinkedHashSet<String>> inZone, int index, List<String> zones) {
		if (!zones.isEmpty()) {
			inZone.computeIfAbsent(index, key -> new LinkedHashSet<>()).addAll(zones);
		}
	}

	/**
	 * Inserts the route planner's detour into every blocked leg; the new waypoints get the higher
	 * altitude of the leg's two ends. Waypoints inside a zone are never moved. The detour points are
	 * then thinned out by visibility ({@link #simplifyDetours}): one whose two neighbours see each other
	 * without crossing a zone's clearance is removed, the sharpest turn first, so no needless point and
	 * no turn sharper than {@link #MAX_DETOUR_TURN_DEG} that a straight leg could avoid is left.
	 *
	 * @param maxWaypoints the mission's waypoint limit, which the fixed mission must keep
	 * @throws MissionNotFixableException when a waypoint is inside a zone, a leg has no safe detour,
	 *                                    or the fixed mission would have more than maxWaypoints
	 */
	public Fix autofix(List<MissionWaypointDto> waypoints, boolean loop, int maxWaypoints) {
		return autofix(waypoints, loop, maxWaypoints, false);
	}

	/**
	 * Like {@link #autofix(List, boolean, int)}; with smoothCorners every corner sharper than
	 * otonom.mission.sharp-turn-deg also gets two points that split the turn, planned with
	 * otonom.mission.turn-radius-m (after the detours, so their corners are smoothed too).
	 */
	public Fix autofix(List<MissionWaypointDto> waypoints, boolean loop, int maxWaypoints, boolean smoothCorners) {
		MissionValidationDto validation = validate(waypoints, loop, null);
		if (!validation.waypointsInZone().isEmpty()) {
			throw new MissionNotFixableException("Yasak bölge içindeki noktalar otomatik düzeltilemez: "
					+ numbers(validation.waypointsInZone()) + ". Bu noktaları taşıyın veya silin.",
					validation.waypointsInZone());
		}
		Map<Integer, MissionLegDto> blockedFrom = new TreeMap<>();
		validation.legs().stream().filter(MissionLegDto::blocked).forEach(leg -> blockedFrom.put(leg.from(), leg));

		List<MissionWaypointDto> fixed = new ArrayList<>();
		List<Integer> added = new ArrayList<>();
		for (int i = 0; i < waypoints.size(); i++) {
			MissionWaypointDto from = waypoints.get(i);
			fixed.add(from);
			MissionLegDto leg = blockedFrom.get(i);
			if (leg == null) {
				continue;
			}
			MissionWaypointDto to = waypoints.get(leg.to());
			RoutePlan route;
			try {
				route = planner.plan(from.lat(), from.lon(), to.lat(), to.lon(),
						routeService.obstaclesAlong(from.lat(), from.lon(), to.lat(), to.lon()));
			} catch (RouteBlockedException e) {
				throw new MissionNotFixableException("Bacak " + (i + 1) + " → " + (leg.to() + 1) + ": " + e.getMessage(),
						List.of());
			}
			double alt = Math.max(from.alt(), to.alt());
			// The last point of the route is the leg's end, which is already in the mission.
			for (List<Double> point : route.waypoints().subList(0, route.waypoints().size() - 1)) {
				added.add(fixed.size());
				fixed.add(new MissionWaypointDto(point.get(0), point.get(1), alt));
			}
		}
		simplifyDetours(fixed, added, loop);
		if (smoothCorners) {
			MissionGeometry.Smoothed smoothed = MissionGeometry.smoothCorners(fixed, loop, properties.sharpTurnDeg(),
					properties.turnRadiusM(), new HashSet<>(added));
			fixed = new ArrayList<>(smoothed.waypoints());
			added = new ArrayList<>(smoothed.added());
		}
		if (fixed.size() > maxWaypoints) {
			throw new MissionNotFixableException("Düzeltilmiş görev " + fixed.size() + " nokta olurdu; en fazla "
					+ maxWaypoints + " nokta olabilir", List.of());
		}
		return new Fix(fixed, added, validate(fixed, loop, null));
	}

	/** A detour point turning sharper than this (degrees) is one the simplification must remove if it can. */
	public static final double MAX_DETOUR_TURN_DEG = 165;

	/**
	 * Removes, one at a time, the detour point (index in added) with the sharpest turn whose two
	 * neighbours are joined by a clear leg, until none can go. The mission's own waypoints stay.
	 * Changes both lists in place.
	 */
	private void simplifyDetours(List<MissionWaypointDto> fixed, List<Integer> added, boolean loop) {
		boolean removed = true;
		while (removed && !added.isEmpty()) {
			removed = false;
			List<Integer> candidates = new ArrayList<>(added);
			candidates.sort(Comparator.comparingDouble((Integer index) -> {
				Double turn = MissionGeometry.turnAt(fixed, loop, index);
				return turn == null ? 0 : turn;
			}).reversed());
			for (int index : candidates) {
				int n = fixed.size();
				Integer next = index + 1 < n ? Integer.valueOf(index + 1) : (loop ? Integer.valueOf(0) : null);
				if (index == 0 || next == null) {
					continue;
				}
				MissionWaypointDto before = fixed.get(index - 1);
				if (!check(before.lat(), before.lon(), fixed.get(next)).crossedZones().isEmpty()) {
					continue;
				}
				fixed.remove(index);
				added.remove(Integer.valueOf(index));
				added.replaceAll(i -> i > index ? i - 1 : i);
				removed = true;
				break;
			}
		}
	}

	/** [from, to] index pairs of the legs between the waypoints, the loop's closing leg last. */
	private static List<int[]> missionLegs(int count, boolean loop) {
		List<int[]> legs = new ArrayList<>();
		for (int i = 0; i + 1 < count; i++) {
			legs.add(new int[] { i, i + 1 });
		}
		if (loop && count >= 2) {
			legs.add(new int[] { count - 1, 0 });
		}
		return legs;
	}

	private LegCheck check(double fromLat, double fromLon, MissionWaypointDto to) {
		return planner.checkLeg(fromLat, fromLon, to.lat(), to.lon(),
				routeService.obstaclesAlong(fromLat, fromLon, to.lat(), to.lon()));
	}

	private static double[] position(DroneLiveState drone) {
		TelemetryMessageDto.Position position = drone.message().position();
		if (position == null || !isCoordinate(position.lat(), 90) || !isCoordinate(position.lon(), 180)) {
			throw new RouteBlockedException(RouteBlockedException.Reason.NO_POSITION, List.of());
		}
		return new double[] { position.lat(), position.lon() };
	}

	private static boolean isCoordinate(Double value, double limit) {
		return value != null && Double.isFinite(value) && Math.abs(value) <= limit;
	}

	/** "2, 5" for the indices 1 and 4: the operator counts from 1. */
	static String numbers(List<Integer> indices) {
		return indices.stream().map(index -> String.valueOf(index + 1)).collect(Collectors.joining(", "));
	}

	/**
	 * @param waypoints  the fixed mission's waypoints
	 * @param added      indices in {@code waypoints} of the inserted detour points
	 * @param validation the fixed mission's validation
	 */
	public record Fix(List<MissionWaypointDto> waypoints, List<Integer> added, MissionValidationDto validation) {
	}

}
