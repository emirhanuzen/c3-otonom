'use strict';

/*
 * The decisions of the mission editor (missions.js), and of the drone labels and mission progress
 * lines (map.js, missions.js), that need no map and no DOM, so they can be
 * tested on their own (src/test/resources/js/mission-logic.test.js, run by MissionLogicJsTest).
 * Exposed as window.OtonomMissionLogic (globalThis.OtonomMissionLogic outside a browser).
 *
 * Waypoints are { lat, lon, alt }; a validation is the core's MissionValidationDto.
 */
(function (root) {
	/** Metres per degree of latitude (mean Earth radius 6 371 008.8 m). */
	const M_PER_DEG_LAT = 111_195;
	/** Space (px) kept free around a mission fitted into the view. */
	const FIT_MARGIN_PX = 40;
	const FIT_MAX_ZOOM = 16;

	/** The waypoints moved by one offset (degrees); order and altitudes are kept. */
	function offsetWaypoints(original, dLat, dLon) {
		return original.map((point) => ({ ...point, lat: point.lat + dLat, lon: point.lon + dLon }));
	}

	/** The mean of the waypoints' positions, or null without waypoints. */
	function centroid(waypoints) {
		if (!waypoints.length) {
			return null;
		}
		const lat = waypoints.reduce((sum, p) => sum + p.lat, 0) / waypoints.length;
		const lon = waypoints.reduce((sum, p) => sum + p.lon, 0) / waypoints.length;
		return { lat, lon };
	}

	/** The offset that puts the waypoints' centroid northM metres north of the position ({ lat, lon }). */
	function offsetToNorthOf(waypoints, position, northM) {
		const center = centroid(waypoints);
		if (!center) {
			return { dLat: 0, dLon: 0 };
		}
		return { dLat: position.lat + northM / M_PER_DEG_LAT - center.lat, dLon: position.lon - center.lon };
	}

	/** [[south, west], [north, east]] around the waypoints (and extra points), or null without points. */
	function boundsOf(waypoints, extra = []) {
		const points = [...waypoints, ...extra];
		if (!points.length) {
			return null;
		}
		const lats = points.map((p) => p.lat);
		const lons = points.map((p) => p.lon);
		return [[Math.min(...lats), Math.min(...lons)], [Math.max(...lats), Math.max(...lons)]];
	}

	/**
	 * Leaflet fitBounds options that keep the mission clear of the right panel: obscuredRightPx is
	 * the width the panel covers at the right edge.
	 */
	function fitOptions(obscuredRightPx = 0) {
		return {
			paddingTopLeft: [FIT_MARGIN_PX, FIT_MARGIN_PX],
			paddingBottomRight: [FIT_MARGIN_PX + Math.max(0, obscuredRightPx), FIT_MARGIN_PX],
			maxZoom: FIT_MAX_ZOOM,
		};
	}

	/**
	 * In "Görevi taşı" mode only a press on the mission itself (a waypoint or a leg) starts moving
	 * it; a press elsewhere is left to the map, which pans.
	 */
	function startsMissionDrag({ moving, busy, confirming, mapBusy, onMission }) {
		return Boolean(moving && onMission && !busy && !confirming && !mapBusy);
	}

	/**
	 * Why the validation does not allow assigning or launching, or null: the first waypoint inside a
	 * zone ("2. nokta yasak bölgede: Kışla - noktayı taşıyın"), else the blocked legs.
	 */
	function validationProblem(validation) {
		if (!validation || validation.ok) {
			return null;
		}
		const inZone = validation.waypointsInZone ?? [];
		if (inZone.length > 0) {
			const index = inZone[0];
			const zones = (validation.waypointZones ?? []).find((z) => z.index === index)?.zones ?? [];
			const more = inZone.length > 1 ? ` (+${inZone.length - 1} nokta daha)` : '';
			return `${index + 1}. nokta yasak bölgede${zones.length ? `: ${zones.join(', ')}` : ''} - noktayı taşıyın${more}`;
		}
		const blocked = (validation.legs ?? []).filter((leg) => leg.blocked).length;
		return blocked > 0 ? `${blocked} bacak bölgeden geçiyor - Otomatik düzelt` : 'Görev yasak bölgelerden geçiyor';
	}

	/**
	 * What the core will measure the drone's waypoint altitudes from (CommandService.altitudeFrame):
	 * the setting (otonom.mission.altitude-frame), but TERRAIN only while the drone's terrainStatus is OK.
	 * Without a drone the setting is shown, since it is what a drone with terrain data gets.
	 *
	 * @param settingFrame 'TERRAIN' or 'RELATIVE'
	 * @param state        the drone's live state (DroneStateResponseDto), or null when no drone is chosen
	 */
	function altitudeFrame(settingFrame, state) {
		if (settingFrame !== 'TERRAIN') {
			return 'RELATIVE';
		}
		if (state == null) {
			return 'TERRAIN';
		}
		return state.terrain?.terrainStatus === 'OK' ? 'TERRAIN' : 'RELATIVE';
	}

	/** The altitude label of the editor: "yerden", "kalkışa göre", or why TERRAIN fell back. */
	function altitudeLabel(settingFrame, state) {
		if (altitudeFrame(settingFrame, state) === 'TERRAIN') {
			return 'yerden';
		}
		return settingFrame === 'TERRAIN' ? 'kalkışa göre, arazi verisi yok' : 'kalkışa göre';
	}

	/**
	 * Why "Kaydet", "İHA'ya ata" and "Görevi başlat" are disabled (null: enabled).
	 *
	 * @param state { id, dirty, name, count, busy, confirming, droneId, validation, launching }
	 */
	function actionReasons(state) {
		const busy = state.busy || state.confirming ? 'İşlem sürüyor' : null;
		let save = busy;
		if (!save && state.count < 2) {
			save = 'En az 2 nokta gerekli';
		} else if (!save && !String(state.name ?? '').trim()) {
			save = 'Görev adı girin';
		} else if (!save && !state.dirty && state.id != null) {
			save = 'Kaydedilecek değişiklik yok';
		}
		let assign = busy;
		if (!assign && (state.id == null || state.dirty)) {
			assign = 'Önce görevi kaydedin';
		} else if (!assign && !state.droneId) {
			assign = 'İHA seçin';
		} else if (!assign) {
			assign = validationProblem(state.validation);
		}
		const launch = assign ?? (state.launching ? 'Bu İHA için başlatma sürüyor' : null);
		return { save, assign, launch };
	}

	// --- Drone labels on the map (map.js) ----------------------------------------------------

	/** Symbols closer than this (px, on the screen) count as overlapping; their labels are stacked. */
	const LABEL_CLUSTER_PX = 40;
	/** The label's normal place below the symbol's center (map.css .drone-label top). */
	const LABEL_TOP_PX = 2;
	/** Height of a label (16 px line, padding, border) plus the gap to the next one in a stack. */
	const LABEL_STEP_PX = 22;
	/** Extra height of a stale drone's label: the data's age is written below it (.drone-age). */
	const LABEL_AGE_PX = 14;
	/** The age line's top below the label's top (map.css: .drone-age top 21 px, .drone-label top 2 px). */
	const LABEL_AGE_TOP_PX = 19;
	/** The middle of a label's height, where its leader line ends. */
	const LABEL_MID_PX = 10;

	/**
	 * Where each drone's label goes, relative to its symbol's position. A drone whose symbol is at
	 * least LABEL_CLUSTER_PX from every other keeps its label in the normal place ({ dx: labelLeft,
	 * dy: LABEL_TOP_PX, leader: false }). Symbols closer than that (also through each other: A near B,
	 * B near C) form a group; the group's labels go into one column right of its rightmost symbol,
	 * stacked from the topmost symbol down in the order of the symbols' heights on the screen, and each
	 * is tied to its symbol by a leader line. Zooming in spreads the symbols, so the labels go back.
	 *
	 * @param markers [{ id, x, y, labelLeft, stale }]: screen position (px) of each symbol, how far right
	 *                of it its label normally starts, and whether the age line is shown below the label
	 * @return { [id]: { dx, dy, leader } }
	 */
	function labelOffsets(markers) {
		const parent = markers.map((_, i) => i);
		const find = (i) => (parent[i] === i ? i : (parent[i] = find(parent[i])));
		for (let i = 0; i < markers.length; i++) {
			for (let j = i + 1; j < markers.length; j++) {
				if (Math.hypot(markers[i].x - markers[j].x, markers[i].y - markers[j].y) < LABEL_CLUSTER_PX) {
					parent[find(i)] = find(j);
				}
			}
		}
		const groups = new Map();
		markers.forEach((marker, i) => {
			const root = find(i);
			if (!groups.has(root)) {
				groups.set(root, []);
			}
			groups.get(root).push(marker);
		});
		const offsets = {};
		groups.forEach((group) => {
			if (group.length === 1) {
				const [marker] = group;
				offsets[marker.id] = { dx: marker.labelLeft, dy: LABEL_TOP_PX, leader: false };
				return;
			}
			group.sort((a, b) => a.y - b.y || a.x - b.x || String(a.id).localeCompare(String(b.id)));
			const column = Math.max(...group.map((m) => m.x + m.labelLeft));
			let top = group[0].y + LABEL_TOP_PX;
			group.forEach((marker) => {
				offsets[marker.id] = { dx: column - marker.x, dy: top - marker.y, leader: true };
				top += LABEL_STEP_PX + (marker.stale ? LABEL_AGE_PX : 0);
			});
		});
		return offsets;
	}

	// --- Mission progress line (missions.js) --------------------------------------------------

	/** { value: '2,4', unit: 'km' }, or metres below a kilometre ({ value: '850', unit: 'm' }). */
	function distanceParts(metres) {
		if (metres < 1000) {
			return { value: String(Math.round(metres)), unit: 'm' };
		}
		return { value: (metres / 1000).toFixed(1).replace('.', ','), unit: 'km' };
	}

	/** "2,4 km", or "850 m" below a kilometre. */
	function formatDistance(metres) {
		const { value, unit } = distanceParts(metres);
		return `${value} ${unit}`;
	}

	/**
	 * The text that replaces the "4/12 · %37" of a mission's progress line in its phase (the core's
	 * missionPhase), or null while the drone flies the mission (the line shows item and percentage):
	 * APPROACH "1. noktaya gidiyor · 2,4 km" (toFirstM unknown: without the distance), COMPLETED
	 * "Tamamlandı", STOPPED "Durduruldu".
	 *
	 * @param progress { phase, toFirstM }
	 */
	function progressPhaseText(progress) {
		switch (progress?.phase) {
			case 'APPROACH':
				return progress.toFirstM == null ? '1. noktaya gidiyor'
					: `1. noktaya gidiyor · ${formatDistance(progress.toFirstM)}`;
			case 'COMPLETED':
				return 'Tamamlandı';
			case 'STOPPED':
				return 'Durduruldu';
			default:
				return null;
		}
	}

	root.OtonomMissionLogic = {
		labelOffsets,
		LABEL_CLUSTER_PX,
		LABEL_TOP_PX,
		LABEL_AGE_TOP_PX,
		LABEL_MID_PX,
		distanceParts,
		formatDistance,
		progressPhaseText,
		M_PER_DEG_LAT,
		offsetWaypoints,
		centroid,
		offsetToNorthOf,
		boundsOf,
		fitOptions,
		startsMissionDrag,
		validationProblem,
		actionReasons,
		altitudeFrame,
		altitudeLabel,
	};
})(typeof window !== 'undefined' ? window : globalThis);
