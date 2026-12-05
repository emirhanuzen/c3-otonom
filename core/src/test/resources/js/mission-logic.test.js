'use strict';

/*
 * Tests of static/js/mission-logic.js, run by MissionLogicJsTest (GraalJS). Each entry of `tests`
 * is one test; a thrown Error fails it.
 */
const Logic = globalThis.OtonomMissionLogic;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

function assertClose(actual, expected, tolerance, what) {
	if (!(Math.abs(actual - expected) <= tolerance)) {
		throw new Error(`${what}: expected ${expected} ± ${tolerance}, was ${actual}`);
	}
}

const MISSION = [
	{ lat: 38.600, lon: 39.200, alt: 100 },
	{ lat: 38.605, lon: 39.210, alt: 150 },
	{ lat: 38.598, lon: 39.215, alt: 120 },
];

const OK = { ok: true, legs: [{ from: 0, to: 1, blocked: false, zones: [] }], waypointsInZone: [], waypointZones: [] };

/** A saved mission, a drone chosen, nothing going on: every action allowed unless a test changes it. */
function state(overrides) {
	return { id: 3, dirty: false, name: 'Artı', count: 3, busy: false, confirming: false, droneId: 1,
		validation: OK, launching: false, ...overrides };
}

const tests = {

	// --- altitude frame of the chosen drone (CommandService.altitudeFrame) -------------------

	'terrain setting with terrainStatus OK is above the ground'() {
		const state = { droneId: 1, terrain: { terrainStatus: 'OK', agl: 80 } };
		assertEqual(Logic.altitudeFrame('TERRAIN', state), 'TERRAIN', 'frame');
		assertEqual(Logic.altitudeLabel('TERRAIN', state), 'yerden', 'label');
	},

	'terrain setting without terrain data falls back to above home'() {
		for (const terrain of [{ terrainStatus: 'PENDING' }, { terrainStatus: 'UNAVAILABLE' },
			{ terrainStatus: null }, null, undefined]) {
			const state = { droneId: 1, terrain };
			assertEqual(Logic.altitudeFrame('TERRAIN', state), 'RELATIVE', `frame of ${JSON.stringify(terrain)}`);
			assertEqual(Logic.altitudeLabel('TERRAIN', state), 'kalkışa göre, arazi verisi yok',
				`label of ${JSON.stringify(terrain)}`);
		}
	},

	'terrain setting without a chosen drone shows the setting'() {
		assertEqual(Logic.altitudeFrame('TERRAIN', null), 'TERRAIN', 'frame');
		assertEqual(Logic.altitudeLabel('TERRAIN', null), 'yerden', 'label');
	},

	'relative setting is above home whatever the terrain'() {
		const state = { droneId: 1, terrain: { terrainStatus: 'OK' } };
		assertEqual(Logic.altitudeFrame('RELATIVE', state), 'RELATIVE', 'frame');
		assertEqual(Logic.altitudeLabel('RELATIVE', state), 'kalkışa göre', 'label');
		assertEqual(Logic.altitudeLabel('RELATIVE', null), 'kalkışa göre', 'label without a drone');
	},

	// --- moving the whole mission -----------------------------------------------------------

	'offset moves every waypoint the same and keeps altitudes and order'() {
		const moved = Logic.offsetWaypoints(MISSION, 0.01, -0.02);
		assertEqual(moved.map((p) => p.alt), [100, 150, 120], 'altitudes');
		moved.forEach((p, i) => {
			assertClose(p.lat - MISSION[i].lat, 0.01, 1e-12, `lat offset of ${i}`);
			assertClose(p.lon - MISSION[i].lon, -0.02, 1e-12, `lon offset of ${i}`);
		});
		// The shape: the distances between the points stay.
		assertClose(moved[1].lat - moved[0].lat, MISSION[1].lat - MISSION[0].lat, 1e-12, 'shape');
	},

	'offset leaves the original waypoints untouched'() {
		const before = JSON.stringify(MISSION);
		Logic.offsetWaypoints(MISSION, 1, 1);
		assertEqual(JSON.stringify(MISSION), before, 'original');
	},

	'centroid is the mean of the waypoints'() {
		const c = Logic.centroid(MISSION);
		assertClose(c.lat, (38.600 + 38.605 + 38.598) / 3, 1e-12, 'lat');
		assertClose(c.lon, (39.200 + 39.210 + 39.215) / 3, 1e-12, 'lon');
		assertEqual(Logic.centroid([]), null, 'no waypoints');
	},

	'next to the drone puts the centroid 1 km north of it'() {
		const drone = { lat: 38.65, lon: 39.25 };
		const { dLat, dLon } = Logic.offsetToNorthOf(MISSION, drone, 1000);
		const c = Logic.centroid(Logic.offsetWaypoints(MISSION, dLat, dLon));
		assertClose((c.lat - drone.lat) * Logic.M_PER_DEG_LAT, 1000, 1e-6, 'metres north');
		assertClose(c.lon, drone.lon, 1e-12, 'same longitude');
	},

	'a drag starts only on the mission itself in move mode'() {
		const base = { moving: true, busy: false, confirming: false, mapBusy: false, onMission: true };
		assertEqual(Logic.startsMissionDrag(base), true, 'on a waypoint or leg');
		// A press on the empty map pans it.
		assertEqual(Logic.startsMissionDrag({ ...base, onMission: false }), false, 'on the empty map');
		assertEqual(Logic.startsMissionDrag({ ...base, moving: false }), false, 'outside move mode');
		assertEqual(Logic.startsMissionDrag({ ...base, busy: true }), false, 'while saving');
		assertEqual(Logic.startsMissionDrag({ ...base, confirming: true }), false, 'while confirming');
		assertEqual(Logic.startsMissionDrag({ ...base, mapBusy: true }), false, 'while picking a GOTO target');
	},

	// --- choosing a mission: fit it into the view ---------------------------------------------------

	'bounds cover every waypoint and the extra points'() {
		assertEqual(Logic.boundsOf(MISSION), [[38.598, 39.2], [38.605, 39.215]], 'mission');
		assertEqual(Logic.boundsOf(MISSION, [{ lat: 38.7, lon: 39.1 }]), [[38.598, 39.1], [38.7, 39.215]], 'with drone');
		assertEqual(Logic.boundsOf([]), null, 'empty');
	},

	'fit keeps a margin and the panel side free'() {
		assertEqual(Logic.fitOptions(320), { paddingTopLeft: [40, 40], paddingBottomRight: [360, 40], maxZoom: 16 },
			'with the panel');
		assertEqual(Logic.fitOptions(), { paddingTopLeft: [40, 40], paddingBottomRight: [40, 40], maxZoom: 16 },
			'without');
		assertEqual(Logic.fitOptions(-5).paddingBottomRight, [40, 40], 'never negative');
	},

	// --- disabled buttons say why --------------------------------------------------------------------

	'a clear saved mission can be assigned and launched'() {
		assertEqual(Logic.actionReasons(state({})), { save: 'Kaydedilecek değişiklik yok', assign: null, launch: null },
			'reasons');
	},

	'a waypoint in a zone names the point and the zone'() {
		const validation = { ok: false, legs: [], waypointsInZone: [1],
			waypointZones: [{ index: 1, zones: ['Şehit Astsubay Kışlası'] }] };
		const reasons = Logic.actionReasons(state({ validation }));
		assertEqual(reasons.assign, '2. nokta yasak bölgede: Şehit Astsubay Kışlası - noktayı taşıyın', 'assign');
		assertEqual(reasons.launch, reasons.assign, 'launch');
	},

	'several waypoints in zones show the first and how many more'() {
		const validation = { ok: false, legs: [], waypointsInZone: [0, 3, 4],
			waypointZones: [{ index: 0, zones: ['Kışla', 'Orduevi'] }] };
		assertEqual(Logic.validationProblem(validation),
			'1. nokta yasak bölgede: Kışla, Orduevi - noktayı taşıyın (+2 nokta daha)', 'reason');
	},

	'blocked legs suggest Otomatik düzelt'() {
		const validation = { ok: false, waypointsInZone: [], waypointZones: [], legs: [
			{ from: 0, to: 1, blocked: true, zones: ['Kışla'] },
			{ from: 1, to: 2, blocked: false, zones: [] },
			{ from: 2, to: 0, blocked: true, zones: ['Orduevi'] }] };
		assertEqual(Logic.actionReasons(state({ validation })).assign, '2 bacak bölgeden geçiyor - Otomatik düzelt',
			'assign');
	},

	'unsaved changes come before the zones'() {
		const reasons = Logic.actionReasons(state({ dirty: true, validation: { ok: false, legs: [], waypointsInZone: [0] } }));
		assertEqual(reasons, { save: null, assign: 'Önce görevi kaydedin', launch: 'Önce görevi kaydedin' }, 'reasons');
		assertEqual(Logic.actionReasons(state({ id: null, dirty: true })).assign, 'Önce görevi kaydedin', 'new mission');
	},

	'save needs two points and a name'() {
		assertEqual(Logic.actionReasons(state({ dirty: true, count: 1 })).save, 'En az 2 nokta gerekli', 'one point');
		assertEqual(Logic.actionReasons(state({ dirty: true, name: '  ' })).save, 'Görev adı girin', 'no name');
		assertEqual(Logic.actionReasons(state({ id: null, dirty: false })).save, null, 'a new mission may be saved');
	},

	'assign needs a drone; launch also waits for a running launch'() {
		assertEqual(Logic.actionReasons(state({ droneId: 0 })).assign, 'İHA seçin', 'no drone');
		const launching = Logic.actionReasons(state({ launching: true }));
		assertEqual([launching.assign, launching.launch], [null, 'Bu İHA için başlatma sürüyor'], 'launching');
	},

	'while busy nothing can be pressed'() {
		assertEqual(Logic.actionReasons(state({ busy: true })),
			{ save: 'İşlem sürüyor', assign: 'İşlem sürüyor', launch: 'İşlem sürüyor' }, 'busy');
		assertEqual(Logic.actionReasons(state({ confirming: true })).launch, 'İşlem sürüyor', 'confirming');
	},

	'a validation still on its way does not block'() {
		assertEqual(Logic.actionReasons(state({ validation: null })).assign, null, 'pending');
	},

	// --- labels of overlapping drones (map.js layoutLabels) ------------------------------------

	'labels of drones far apart stay in their normal place'() {
		const offsets = Logic.labelOffsets([
			{ id: 1, x: 100, y: 100, labelLeft: 22, stale: false },
			{ id: 2, x: 140, y: 100, labelLeft: 22, stale: false },   // exactly 40 px: not overlapping
		]);
		assertEqual(offsets, { 1: { dx: 22, dy: 2, leader: false }, 2: { dx: 22, dy: 2, leader: false } }, 'offsets');
	},

	'labels of drones closer than 40 px are stacked in one column with leader lines'() {
		const offsets = Logic.labelOffsets([
			{ id: 1, x: 110, y: 105, labelLeft: 22, stale: false },
			{ id: 2, x: 100, y: 100, labelLeft: 22, stale: false },
			{ id: 3, x: 400, y: 400, labelLeft: 22, stale: false },
		]);
		// Sorted by height on the screen: drone 2 (y 100) first; the column is right of the rightmost symbol.
		assertEqual(offsets[2], { dx: 32, dy: 2, leader: true }, 'upper drone');
		assertEqual(offsets[1], { dx: 22, dy: 2 + 22 - 5, leader: true }, 'lower drone, one label further down');
		assertEqual(offsets[3], { dx: 22, dy: 2, leader: false }, 'the drone far away');
		// The labels do not overlap: their tops (relative to the screen) are a label's height apart.
		assertEqual((105 + offsets[1].dy) - (100 + offsets[2].dy), 22, 'gap');
	},

	'a chain of close drones is one group and a stale label leaves room for its age'() {
		const offsets = Logic.labelOffsets([
			{ id: 'a', x: 0, y: 0, labelLeft: 20, stale: true },
			{ id: 'b', x: 30, y: 10, labelLeft: 20, stale: false },
			{ id: 'c', x: 60, y: 20, labelLeft: 20, stale: false },   // 70 px from a, but close to b
		]);
		assertEqual([offsets.a.leader, offsets.b.leader, offsets.c.leader], [true, true, true], 'all stacked');
		assertEqual([0 + offsets.a.dy, 10 + offsets.b.dy, 20 + offsets.c.dy], [2, 2 + 22 + 14, 2 + 44 + 14], 'tops');
		assertEqual([offsets.a.dx, offsets.b.dx, offsets.c.dx], [80, 50, 20], 'one column');
	},

	'zoomed in, the same drones get their normal labels back'() {
		// The same two drones at twice the zoom: 4 times the distance on the screen.
		const near = Logic.labelOffsets([{ id: 1, x: 0, y: 0, labelLeft: 22 }, { id: 2, x: 15, y: 0, labelLeft: 22 }]);
		const far = Logic.labelOffsets([{ id: 1, x: 0, y: 0, labelLeft: 22 }, { id: 2, x: 60, y: 0, labelLeft: 22 }]);
		assertEqual(near[1].leader, true, 'zoomed out');
		assertEqual(far, { 1: { dx: 22, dy: 2, leader: false }, 2: { dx: 22, dy: 2, leader: false } }, 'zoomed in');
	},

	// --- mission progress line (missions.js progressParts) -----------------------------------

	'before the first waypoint the line says how far it is instead of %0'() {
		assertEqual(Logic.progressPhaseText({ phase: 'APPROACH', toFirstM: 2400 }), '1. noktaya gidiyor · 2,4 km', 'km');
		assertEqual(Logic.progressPhaseText({ phase: 'APPROACH', toFirstM: 850.4 }), '1. noktaya gidiyor · 850 m', 'm');
		assertEqual(Logic.progressPhaseText({ phase: 'APPROACH', toFirstM: null }), '1. noktaya gidiyor', 'unknown');
		assertEqual(Logic.distanceParts(12345), { value: '12,3', unit: 'km' }, 'parts');
	},

	'completed and stopped missions say so; a flown mission shows its numbers'() {
		assertEqual(Logic.progressPhaseText({ phase: 'COMPLETED' }), 'Tamamlandı', 'completed');
		assertEqual(Logic.progressPhaseText({ phase: 'STOPPED' }), 'Durduruldu', 'stopped');
		assertEqual(Logic.progressPhaseText({ phase: 'ACTIVE' }), null, 'active');
		// An older core without missionPhase.
		assertEqual(Logic.progressPhaseText({ phase: null }), null, 'no phase');
	},
};
