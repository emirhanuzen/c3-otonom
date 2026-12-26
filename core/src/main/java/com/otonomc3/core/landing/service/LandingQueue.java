package com.otonomc3.core.landing.service;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

import com.otonomc3.core.command.service.CommandType;

/**
 * The landing sequence the core appends to every ROUTE and MISSION_UPLOAD (the {@value #PARAM} param, the
 * params of a LAND at the home): the edge adapter uploads it after the mission as [DO_LAND_START, home at the
 * RTL altitude, approach, NAV_LAND]. The mission never flies into it by itself; the autopilot's battery
 * failsafe (BATT_FS_CRT_ACT=2, Land) jumps to its DO_LAND_START, also without the core or a link.
 *
 * <p>Where it starts on board (the item numbers MISSION_CURRENT reports, 0 being home): a ROUTE of n waypoints
 * ends with its NAV_LOITER_UNLIM at item n, an open MISSION_UPLOAD the same; a looped MISSION_UPLOAD has its
 * DO_JUMP at item n + 1. Pure computation.
 */
public final class LandingQueue {

	/** The param of ROUTE and MISSION_UPLOAD that carries the landing: {"approach": [...], "land": [...]}. */
	public static final String PARAM = "landing";
	/** DO_LAND_START, home, approach, NAV_LAND. */
	public static final int ITEMS = 4;

	private LandingQueue() {
	}

	/**
	 * The item number of the landing sequence's DO_LAND_START in the mission these params put on board, or
	 * empty when it has none (another type, or a ROUTE / MISSION_UPLOAD without {@value #PARAM}).
	 */
	public static OptionalInt startSeq(CommandType type, Map<String, ?> params) {
		if ((type != CommandType.ROUTE && type != CommandType.MISSION_UPLOAD) || params == null
				|| !(params.get(PARAM) instanceof Map<?, ?>) || !(params.get("waypoints") instanceof List<?> waypoints)
				|| waypoints.isEmpty()) {
			return OptionalInt.empty();
		}
		boolean loop = type == CommandType.MISSION_UPLOAD && Boolean.TRUE.equals(params.get("loop"));
		return OptionalInt.of(waypoints.size() + (loop ? 2 : 1));
	}

	/** True when MISSION_CURRENT {@code seq} lies in the landing sequence that starts at {@code startSeq}. */
	public static boolean contains(int startSeq, Integer seq) {
		return seq != null && seq >= startSeq && seq < startSeq + ITEMS;
	}

}
