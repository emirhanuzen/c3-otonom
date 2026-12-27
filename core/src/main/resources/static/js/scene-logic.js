'use strict';

/*
 * The arithmetic of the 3D view (view3d.js; docs/design/3d-gorunum.md, section 4), without Cesium, a map or a page, so it
 * is tested on its own (src/test/resources/js/scene-logic.test.js, run by SceneLogicJsTest). Exposed as
 * window.OtonomSceneLogic (globalThis.OtonomSceneLogic outside a browser). Needs replay-logic.js (lerpAngle).
 *
 * Heights are metres above the WGS84 ellipsoid, which is what Cesium draws with. The telemetry's altitudes are not: they
 * are above the home point (altRel) or the sea (altMsl), so every drone is placed on the ground at its home + altRel.
 */
(function (root) {
	const { lerpAngle } = root.OtonomReplayLogic;
	const RAD = Math.PI / 180;
	const M_PER_DEG_LAT = 111_195;
	/** Leaflet's metres per pixel at zoom 0 on the equator (256 px tiles). */
	const MPP_ZOOM_0 = 156_543.034;
	const MIN_ZOOM = 2;
	const MAX_ZOOM = 19;
	/** Positions come every 200 ms and are drawn this much later, so there is always a next one to move towards. */
	const DRAW_DELAY_MS = 200;
	/** Between two positions further apart than this nothing is known: the drone jumps instead of gliding. */
	const MAX_GAP_MS = 3000;
	/** The chase camera: behind and above the drone, looking the way it flies. */
	const FOLLOW_BEHIND_M = 300;
	const FOLLOW_ABOVE_M = 120;
	const TRAIL_STEP_MS = 1000;
	const TRAIL_MAX_POINTS = 3000;
	const TRAIL_PIECES = 10;
	/** A no-fly zone without a ceiling is drawn this high, and says that it has none. */
	const OPEN_TOP_M = 1500;
	/** At least this much of it is drawn when its floor is higher than that. */
	const OPEN_MIN_M = 500;
	/** Slower than this over FPS_WINDOW_MS (median): the low quality is switched on. */
	const MIN_FPS = 20;
	const FPS_WINDOW_MS = 10_000;
	const FPS_MIN_FRAMES = 20;
	/** "Arazi rengi" of the "Katmanlar" drawer; the first is the default. */
	const TERRAIN_COLORS = ['natural', 'muted'];
	/**
	 * Cesium's ImageryLayer settings by terrain color and theme. natural: the picture's own colors, in the dark theme only
	 * a little darker. muted: dim and nearly gray, as --tile-filter does for the 2D tiles; its alpha lets the globe's base
	 * color (--bg-2) through, which gives the slight blue gray tone. Every look sets every value, so each replaces the other.
	 */
	const IMAGERY_LOOK = {
		natural: {
			dark: { saturation: 1, brightness: 0.85, contrast: 1, alpha: 1 },
			light: { saturation: 1, brightness: 1, contrast: 1, alpha: 1 },
		},
		muted: {
			dark: { saturation: 0.2, brightness: 0.45, contrast: 0.9, alpha: 0.6 },
			light: { saturation: 0.45, brightness: 1.05, contrast: 0.9, alpha: 0.85 },
		},
	};

	const clamp = (value, min, max) => Math.max(min, Math.min(max, value));
	const mod360 = (deg) => ((deg % 360) + 360) % 360;

	function distanceM(a, b) {
		const y = (b.lat - a.lat) * M_PER_DEG_LAT;
		const x = (b.lon - a.lon) * M_PER_DEG_LAT * Math.cos((a.lat + b.lat) / 2 * RAD);
		return Math.hypot(x, y);
	}

	// --- Heights ----------------------------------------------------------------------------------

	/** null while the ground at the home or the altitude is unknown: such a drone is not drawn rather than drawn wrong. */
	function droneHeight(homeGround, altRel) {
		return homeGround == null || altRel == null ? null : homeGround + altRel;
	}

	/** @param frame 'TERRAIN': alt is above the ground under the point, 'RELATIVE': above the home */
	function waypointHeight(frame, homeGround, ground, alt) {
		return droneHeight(frame === 'TERRAIN' ? ground : homeGround, alt);
	}

	/**
	 * The ellipsoid's height at sea level near a place, from the closest home whose ground and altitude above the sea are
	 * both known: [{ lat, lon, ground, altMsl }]. null without one: a zone given above the sea cannot be placed then.
	 */
	function seaLevel(homes, place) {
		const known = homes.filter((home) => home.ground != null && home.altMsl != null);
		const [closest] = known.sort((a, b) => distanceM(a, place) - distanceM(b, place));
		return closest ? closest.ground - closest.altMsl : null;
	}

	/**
	 * From where to where a no-fly zone reaches over ground of this height: { bottom, top, open }, open being "no ceiling"
	 * (drawn up to OPEN_TOP_M). null when it is given above the sea and sea is unknown, or no part of it is above ground.
	 * @param zone { floorM, ceilingM, altitudeRef: 'AGL' | 'MSL' }, floorM null: from the ground
	 */
	function zoneSpan(zone, ground, sea) {
		const msl = zone.altitudeRef === 'MSL';
		if (msl && sea == null && (zone.floorM != null || zone.ceilingM != null)) {
			return null;
		}
		const base = msl ? sea : ground;
		const bottom = zone.floorM == null ? ground : Math.max(ground, base + zone.floorM);
		const open = zone.ceilingM == null;
		const top = open ? Math.max(ground + OPEN_TOP_M, bottom + OPEN_MIN_M) : base + zone.ceilingM;
		return top > bottom ? { bottom, top, open } : null;
	}

	/** "Taban yer · Tavan yok", "Taban 50 m · Tavan 120 m (yerden)" or "... (deniz seviyesinden)". */
	function zoneAltitudeText({ floorM, ceilingM, altitudeRef }) {
		const msl = altitudeRef === 'MSL';
		const fromGround = floorM == null || (!msl && floorM === 0);
		const floor = fromGround ? 'Taban yer' : `Taban ${Math.round(floorM)} m`;
		const ceiling = ceilingM == null ? 'Tavan yok' : `Tavan ${Math.round(ceilingM)} m`;
		const from = fromGround && ceilingM == null ? '' : (msl ? ' (deniz seviyesinden)' : ' (yerden)');
		return `${floor} · ${ceiling}${from}`;
	}

	/** count points on a circle round a place, from the north clockwise; the first is not repeated. */
	function circlePoints({ lat, lon }, radiusM, count = 64) {
		return Array.from({ length: count }, (_, i) => {
			const angle = i / count * 2 * Math.PI;
			return { lat: lat + radiusM * Math.cos(angle) / M_PER_DEG_LAT,
				lon: lon + radiusM * Math.sin(angle) / (M_PER_DEG_LAT * Math.cos(lat * RAD)) };
		});
	}

	// --- Collision protection cylinders ---------------------------------------------------------------

	/**
	 * The cylinders round a drone: [{ radius, halfHeight, tone, fill, dashed }] in metres, sizes from the core's settings
	 * (GET /api/ui/config, conflict). With a WARNING the warning one; with a CRITICAL the critical one inside it, the outer
	 * dashed. Without an alarm none, or with always the warning one in neutral, edge only. None while the sizes are unknown.
	 * @param severity of the drone's highest active collision alarm, null without one
	 */
	function protectionCylinders(severity, thresholds, always = false) {
		if (!thresholds || (severity === null && !always)) {
			return [];
		}
		const outer = { radius: thresholds.warnHorizontalM, halfHeight: thresholds.warnVerticalM };
		if (severity === null) {
			return [{ ...outer, tone: '--text-3', fill: 0, dashed: false }];
		}
		const critical = severity === 'CRITICAL';
		return [
			{ ...outer, tone: '--warn', fill: 0.08, dashed: critical },
			...(critical ? [{ radius: thresholds.criticalHorizontalM, halfHeight: thresholds.criticalVerticalM, tone: '--crit',
				fill: 0.08, dashed: false }] : []),
		];
	}

	// --- Orientation ------------------------------------------------------------------------------

	/**
	 * The angles (radians) for Cesium's HeadingPitchRoll of the aircraft model. This is the only place that knows the
	 * model's axes: Cesium turns a glTF's forward (+Z) to its local +x, which points EAST at heading 0, so the heading is
	 * 90° less. Pitch (nose up) and roll (right wing down) have the telemetry's signs already. Without roll or pitch the
	 * model is level (attitudeKnown: false, which the view says); without a heading it points north.
	 */
	function modelAngles(heading, pitch, roll) {
		const attitudeKnown = pitch != null && roll != null;
		return {
			heading: ((heading ?? 0) - 90) * RAD,
			pitch: attitudeKnown ? pitch * RAD : 0,
			roll: attitudeKnown ? roll * RAD : 0,
			attitudeKnown,
		};
	}

	// --- Movement between two broadcasts ------------------------------------------------------------

	/** A drone's live state as a sample; null without a position. */
	function sampleOf(state, at) {
		const { lat, lon, altRel, heading } = state.position ?? {};
		return lat == null || lon == null ? null : { at, lat, lon, altRel: altRel ?? null, heading: heading ?? null,
			pitch: state.attitude?.pitch ?? null, roll: state.attitude?.roll ?? null };
	}

	/** Between two values; null when either is unknown at its end. */
	function mix(a, b, f) {
		return a == null || b == null ? (f < 1 ? a : b) : a + (b - a) * f;
	}

	/** The turning way for an angle, the short way round; in (-180, 180]. */
	function mixTurn(a, b, f) {
		const angle = lerpAngle(a, b, f);
		return a == null || b == null || angle == null ? (f < 1 ? a : b) : (angle > 180 ? angle - 360 : angle);
	}

	/** The drone at a time, from its samples in time order: glides between two, stays at the first and last. */
	function interpolate(samples, at) {
		let next = samples.findIndex((sample) => sample.at > at);
		if (next === 0) {
			return samples[0];
		}
		if (next === -1) {
			return samples.at(-1) ?? null;
		}
		const a = samples[next - 1];
		const b = samples[next];
		if (b.at - a.at > MAX_GAP_MS) {
			return a;
		}
		const f = (at - a.at) / (b.at - a.at);
		return {
			at,
			lat: mix(a.lat, b.lat, f),
			lon: mix(a.lon, b.lon, f),
			altRel: mix(a.altRel, b.altRel, f),
			heading: a.heading == null || b.heading == null ? (a.heading ?? b.heading) : lerpAngle(a.heading, b.heading, f),
			pitch: mix(a.pitch, b.pitch, f),
			roll: mixTurn(a.roll, b.roll, f),
		};
	}

	/** Drops the samples that no drawing at or after a time needs. */
	function dropOld(samples, at) {
		while (samples.length > 2 && samples[1].at <= at) {
			samples.shift();
		}
	}

	// --- How a drone is shown -----------------------------------------------------------------------

	/**
	 * 'model' up to modelMaxDistanceM from the camera, 'icon' (the map's symbol) up to iconMaxDistanceM, 'point' beyond.
	 * Behind the terrain there is no model, which would be hidden, but the symbol (decision K7).
	 */
	function representation(distance, occluded, { modelMaxDistanceM, iconMaxDistanceM }) {
		if (distance >= iconMaxDistanceM) {
			return 'point';
		}
		return distance >= modelMaxDistanceM || occluded ? 'icon' : 'model';
	}

	/**
	 * Is a drone this far from the camera behind the terrain, which the line of sight hits at terrainDistance (null: never)?
	 * The terrain is drawn coarser far away, so a hit just before a drone standing on the ground does not count.
	 */
	function isBehindTerrain(droneDistance, terrainDistance) {
		return terrainDistance != null && terrainDistance < droneDistance - Math.max(15, droneDistance * 0.02);
	}

	// --- Scale and camera ----------------------------------------------------------------------------

	const pixelsPerRadius = (viewHeightPx, fovy) => viewHeightPx / (2 * Math.tan(fovy / 2));

	/** How far from the camera a point is seen at the scale of a Leaflet zoom. */
	function zoomToRange(zoom, lat, viewHeightPx, fovy) {
		return MPP_ZOOM_0 * Math.cos(lat * RAD) / 2 ** zoom * pixelsPerRadius(viewHeightPx, fovy);
	}

	/** The nearest whole Leaflet zoom; zoomToRange's inverse. */
	function rangeToZoom(range, lat, viewHeightPx, fovy) {
		const mpp = Math.max(range, 1) / pixelsPerRadius(viewHeightPx, fovy);
		return clamp(Math.round(Math.log2(MPP_ZOOM_0 * Math.cos(lat * RAD) / mpp)), MIN_ZOOM, MAX_ZOOM);
	}

	/**
	 * Where the camera is seen from its target, in the target's east-north-up axes, when it looks along heading and pitch
	 * (degrees, pitch negative downwards) from range metres away.
	 */
	function cameraOffset({ heading, pitch, range }) {
		const level = range * Math.cos(pitch * RAD);
		return { x: -level * Math.sin(heading * RAD), y: -level * Math.cos(heading * RAD), z: -range * Math.sin(pitch * RAD) };
	}

	/** cameraOffset's inverse. */
	function cameraAngles({ x, y, z }) {
		const range = Math.hypot(x, y, z);
		return { heading: mod360(Math.atan2(-x, -y) / RAD), pitch: -Math.asin(clamp(z / range, -1, 1)) / RAD, range };
	}

	/** The chase camera of a drone: turn is how far the operator turned it round the drone, 0 behind. */
	const FOLLOW_START = Object.freeze({
		turn: 0,
		pitch: -Math.atan2(FOLLOW_ABOVE_M, FOLLOW_BEHIND_M) / RAD,
		range: Math.hypot(FOLLOW_BEHIND_M, FOLLOW_ABOVE_M),
	});

	const followAngles = (follow, heading) => ({ heading: mod360((heading ?? 0) + follow.turn), pitch: follow.pitch,
		range: follow.range });

	/** The follow of a camera the operator moved to these angles. */
	const followOf = (angles, heading) => ({ turn: mod360(angles.heading - (heading ?? 0)), pitch: angles.pitch,
		range: angles.range });

	// --- Lines -----------------------------------------------------------------------------------------

	/** The trail's points from a time on, one a second at most and TRAIL_MAX_POINTS in all (the newest ones). */
	function thinTrail(points, fromMs, toMs) {
		const kept = [];
		points.forEach((point) => {
			if (point.time < fromMs || point.time > toMs || point.altRel == null) {
				return;
			}
			if (kept.length === 0 || point.time - kept.at(-1).time >= TRAIL_STEP_MS) {
				kept.push(point);
			}
		});
		return kept.slice(-TRAIL_MAX_POINTS);
	}

	/**
	 * A recorded trail's pieces ([lat, lon, altRel], cut at gaps: replay-logic.js) as { lat, lon, altRel } with at most
	 * TRAIL_MAX_POINTS in all, evenly thinned; both ends of every piece stay.
	 */
	function thinPieces(pieces, maxPoints = TRAIL_MAX_POINTS) {
		const known = pieces.map((piece) => piece.filter((point) => point[2] != null));
		const step = Math.max(1, Math.ceil(known.reduce((sum, piece) => sum + piece.length, 0) / maxPoints));
		return known.filter((piece) => piece.length > 0)
			.map((piece) => piece.filter((_, i) => i % step === 0 || i === piece.length - 1)
				.map(([lat, lon, altRel]) => ({ lat, lon, altRel })));
	}

	/**
	 * The trail in up to TRAIL_PIECES steps that fade with age: [{ points, opacity }], oldest first.
	 * @param trail its connected parts, oldest first: one, or more when a replay's record has gaps, which stay open
	 */
	function trailPieces(trail, maxOpacity) {
		const legs = trail.reduce((sum, part) => sum + Math.max(0, part.length - 1), 0);
		if (legs < 1) {
			return [];
		}
		const count = Math.min(TRAIL_PIECES, legs);
		const result = [];
		let before = 0;
		trail.forEach((part) => {
			const partLegs = Math.max(0, part.length - 1);
			for (let i = 0; i < count; i++) {
				const from = Math.max(0, Math.floor(i * legs / count) - before);
				const to = Math.min(partLegs, Math.floor((i + 1) * legs / count) - before);
				if (to > from) {
					result.push({ points: part.slice(from, to + 1), opacity: maxOpacity * (i + 1 + TRAIL_PIECES - count) / TRAIL_PIECES });
				}
			}
			before += partLegs;
		});
		return result;
	}

	/**
	 * Points along a leg, both ends included, with the altitude in between: a leg flown above the ground follows it, so
	 * the ground has to be known every stepM metres.
	 */
	function alongLeg(from, to, stepM = 100, maxPoints = 60) {
		const count = clamp(Math.ceil(distanceM(from, to) / stepM), 1, maxPoints - 1);
		return Array.from({ length: count + 1 }, (_, i) => ({ lat: mix(from.lat, to.lat, i / count),
			lon: mix(from.lon, to.lon, i / count), alt: mix(from.alt, to.alt, i / count) }));
	}

	// --- Terrain and imagery (decision K1) ------------------------------------------------------------------

	const TERRAIN_REASONS = {
		NO_TOKEN: 'token yok',
		ION_FAILED: "ion'a ulaşılamadı",
		NO_CONFIG: 'arayüz ayarları alınamadı',
	};

	/**
	 * What to try, best first. ion only with a token, so that without one no request ever goes to it; then flat ground
	 * with OpenStreetMap, then the coarse images that come with Cesium.
	 */
	function sourcePlan(token) {
		return token ? { terrain: ['ION', 'FLAT'], imagery: ['ION', 'OSM', 'NATURAL_EARTH'] }
			: { terrain: ['FLAT'], imagery: ['OSM', 'NATURAL_EARTH'] };
	}

	/** @param reason why the ground is flat: a key of TERRAIN_REASONS, null with real terrain */
	function sourceText(terrain, imagery, reason) {
		const imageries = { ION: 'uydu (Cesium ion)', OSM: 'OpenStreetMap', NATURAL_EARTH: 'Natural Earth (düşük çözünürlük)' };
		const ground = terrain === 'ION' ? 'gerçek (Cesium ion)' : `düz (${TERRAIN_REASONS[reason] ?? 'arazi yok'})`;
		return { terrain: `Arazi: ${ground}`, imagery: `Görüntü: ${imageries[imagery] ?? 'yok'}` };
	}

	// --- Speed ----------------------------------------------------------------------------------------------

	/** The median frame rate of frames [{ at, ms }] once they span FPS_WINDOW_MS, else null. */
	function medianFps(frames) {
		if (frames.length < FPS_MIN_FRAMES || frames.at(-1).at - frames[0].at < FPS_WINDOW_MS * 0.9) {
			return null;
		}
		const times = frames.map((frame) => frame.ms).sort((a, b) => a - b);
		return 1000 / times[Math.floor(times.length / 2)];
	}

	const isTooSlow = (frames) => (medianFps(frames) ?? Infinity) < MIN_FPS;

	// --- Terrain color ----------------------------------------------------------------------------

	/** The stored choice, or the default for anything that is not one. */
	const terrainColorOf = (value) => (TERRAIN_COLORS.includes(value) ? value : TERRAIN_COLORS[0]);

	const imageryLook = (terrainColor, theme) => IMAGERY_LOOK[terrainColor][theme];

	/** The dark contour on each side of a line (px): only the natural picture has colors a line can get lost in. */
	const lineContourPx = (terrainColor) => (terrainColor === 'natural' ? 1.5 : 0);

	/** A zone's edge without its contour (px). A temporary one's yellow dashes are close to dry soil: wider on it. */
	function zoneLineWidth(terrainColor, { kind, effective }, selected) {
		const width = selected ? 3.5 : 2;
		return terrainColor === 'natural' && effective && kind === 'TEMPORARY' ? width + 1 : width;
	}

	root.OtonomSceneLogic = {
		DRAW_DELAY_MS,
		FPS_WINDOW_MS,
		FOLLOW_START,
		TRAIL_PIECES,
		TRAIL_MAX_POINTS,
		distanceM,
		droneHeight,
		waypointHeight,
		seaLevel,
		zoneSpan,
		zoneAltitudeText,
		circlePoints,
		protectionCylinders,
		modelAngles,
		sampleOf,
		interpolate,
		dropOld,
		representation,
		isBehindTerrain,
		zoomToRange,
		rangeToZoom,
		cameraOffset,
		cameraAngles,
		followAngles,
		followOf,
		thinTrail,
		thinPieces,
		trailPieces,
		alongLeg,
		sourcePlan,
		sourceText,
		medianFps,
		isTooSlow,
		terrainColorOf,
		imageryLook,
		lineContourPx,
		zoneLineWidth,
	};
})(typeof window !== 'undefined' ? window : globalThis);
