'use strict';

/*
 * Tests of static/js/scene-logic.js, run by SceneLogicJsTest (GraalJS). Each entry of `tests` is one test; a thrown Error
 * fails it.
 */
const Logic = globalThis.OtonomSceneLogic;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

function assertNear(actual, expected, tolerance, what) {
	if (!(Math.abs(actual - expected) <= tolerance)) {
		throw new Error(`${what}: expected ${expected} ± ${tolerance}, was ${actual}`);
	}
}

const RAD = Math.PI / 180;

/**
 * Where the model's nose, right wing and top point in east-north-up, by Cesium's documented HeadingPitchRoll: heading about
 * the negative z axis, pitch about the negative y axis, roll about the positive x axis (roll first); and by its glTF rule
 * that the model's forward is local +x, its left +y, its up +z. The real Cesium is compared with this in the browser check.
 */
function bodyAxes({ heading, pitch, roll }) {
	const turn = (v) => {
		let [x, y, z] = v;
		[y, z] = [y * Math.cos(roll) - z * Math.sin(roll), y * Math.sin(roll) + z * Math.cos(roll)];
		[x, z] = [x * Math.cos(pitch) - z * Math.sin(pitch), x * Math.sin(pitch) + z * Math.cos(pitch)];
		[x, y] = [x * Math.cos(heading) + y * Math.sin(heading), -x * Math.sin(heading) + y * Math.cos(heading)];
		return { east: x, north: y, up: z };
	};
	return { nose: turn([1, 0, 0]), rightWing: turn([0, -1, 0]), top: turn([0, 0, 1]) };
}

const axes = (heading, pitch, roll) => bodyAxes(Logic.modelAngles(heading, pitch, roll));

function assertPoints(actual, [east, north, up], what) {
	assertNear(actual.east, east, 1e-9, `${what} east`);
	assertNear(actual.north, north, 1e-9, `${what} north`);
	assertNear(actual.up, up, 1e-9, `${what} up`);
}

const state = (lat, lon, altRel, heading, pitch, roll) => ({ position: { lat, lon, altRel, heading }, attitude: { pitch, roll } });

globalThis.tests = {
	// --- Orientation ---

	'flying north the nose points north and the right wing east'() {
		const level = axes(0, 0, 0);
		assertPoints(level.nose, [0, 1, 0], 'nose');
		assertPoints(level.rightWing, [1, 0, 0], 'right wing');
		assertPoints(level.top, [0, 0, 1], 'top');
	},

	'flying east, south and west the nose follows'() {
		assertPoints(axes(90, 0, 0).nose, [1, 0, 0], 'east');
		assertPoints(axes(180, 0, 0).nose, [0, -1, 0], 'south');
		assertPoints(axes(270, 0, 0).nose, [-1, 0, 0], 'west');
	},

	'banked 30 degrees right the right wing is down, whatever the heading'() {
		[0, 45, 135, 250].forEach((heading) => {
			const banked = axes(heading, 0, 30);
			assertNear(banked.rightWing.up, -Math.sin(30 * RAD), 1e-9, `right wing at ${heading}`);
			assertNear(banked.nose.up, 0, 1e-9, `nose level at ${heading}`);
		});
		assertPoints(axes(0, 0, 30).rightWing, [Math.cos(30 * RAD), 0, -0.5], 'right wing flying north');
		assertNear(axes(0, 0, -30).rightWing.up, 0.5, 1e-9, 'banked left it is up');
	},

	'climbing the nose is up, banked or not'() {
		assertPoints(axes(0, 15, 0).nose, [0, Math.cos(15 * RAD), Math.sin(15 * RAD)], 'nose flying north');
		assertNear(axes(200, 15, 40).nose.up, Math.sin(15 * RAD), 1e-9, 'nose while banked');
		assertNear(axes(200, -15, 0).nose.up, -Math.sin(15 * RAD), 1e-9, 'descending');
	},

	'without roll or pitch the model is level but keeps its heading'() {
		[[null, null], [5, null], [null, 30]].forEach(([pitch, roll]) => {
			const angles = Logic.modelAngles(90, pitch, roll);
			assertEqual(angles.attitudeKnown, false, 'known');
			assertPoints(bodyAxes(angles).nose, [1, 0, 0], 'nose');
			assertPoints(bodyAxes(angles).top, [0, 0, 1], 'top');
		});
		assertEqual(Logic.modelAngles(90, 0, 0).attitudeKnown, true, 'zero is known');
	},

	'from 359 to 1 degrees the model turns through north, not round'() {
		const samples = [Logic.sampleOf(state(38, 39, 100, 359, 0, 0), 0), Logic.sampleOf(state(38, 39, 100, 1, 0, 0), 200)];
		for (let at = 0; at <= 200; at += 20) {
			const { heading } = Logic.interpolate(samples, at);
			assertNear(axes(heading, 0, 0).nose.north, 1, 0.001, `nose at ${at} ms (${heading})`);
		}
		assertNear(Logic.interpolate(samples, 100).heading % 360, 0, 1e-9, 'halfway');
		const back = [Logic.sampleOf(state(38, 39, 100, 1, 0, 0), 0), Logic.sampleOf(state(38, 39, 100, 359, 0, 0), 200)];
		assertNear(axes(Logic.interpolate(back, 50).heading, 0, 0).nose.north, 1, 0.001, 'and back');
	},

	// --- Movement ---

	'a drone glides between two positions'() {
		const samples = [Logic.sampleOf(state(38, 39, 100, 10, 2, -20), 1000), Logic.sampleOf(state(38.001, 39.002, 110, 20, 4, 20), 1200)];
		const half = Logic.interpolate(samples, 1100);
		assertNear(half.lat, 38.0005, 1e-9, 'lat');
		assertNear(half.lon, 39.001, 1e-9, 'lon');
		assertNear(half.altRel, 105, 1e-9, 'altRel');
		assertNear(half.heading, 15, 1e-9, 'heading');
		assertNear(half.pitch, 3, 1e-9, 'pitch');
		assertNear(half.roll, 0, 1e-9, 'roll');
		assertNear(Logic.interpolate(samples, 1050).roll, -10, 1e-9, 'roll left of level');
	},

	'before the first and after the last position it stays there'() {
		const samples = [Logic.sampleOf(state(38, 39, 100, 0, 0, 0), 1000), Logic.sampleOf(state(38.1, 39, 100, 0, 0, 0), 1200)];
		assertEqual(Logic.interpolate(samples, 0).lat, 38, 'before');
		assertEqual(Logic.interpolate(samples, 5000).lat, 38.1, 'after');
		assertEqual(Logic.interpolate([], 5000), null, 'none');
	},

	'over a gap it jumps instead of gliding'() {
		const samples = [Logic.sampleOf(state(38, 39, 100, 0, 0, 0), 0), Logic.sampleOf(state(38.1, 39, 100, 0, 0, 0), 5000)];
		assertEqual(Logic.interpolate(samples, 4000).lat, 38, 'in the gap');
	},

	'an unknown roll is not made up between two samples'() {
		const samples = [Logic.sampleOf(state(38, 39, 100, 0, null, null), 0), Logic.sampleOf(state(38, 39, 100, 0, 5, 20), 200)];
		assertEqual(Logic.interpolate(samples, 100).roll, null, 'roll');
		assertEqual(Logic.interpolate(samples, 200).roll, 20, 'roll once known');
		assertEqual(Logic.sampleOf({ position: { altRel: 5 } }, 0), null, 'no position');
	},

	'samples that are no longer needed go'() {
		const samples = [0, 200, 400, 600].map((at) => Logic.sampleOf(state(38, 39, 100, 0, 0, 0), at));
		Logic.dropOld(samples, 450);
		assertEqual(samples.map((s) => s.at), [400, 600], 'kept');
	},

	// --- Heights ---

	'a drone is drawn above the ground at its home'() {
		assertEqual(Logic.droneHeight(890, 100), 990, 'terrain');
		assertEqual(Logic.droneHeight(0, 100), 100, 'flat');
		assertEqual(Logic.droneHeight(null, 100), null, 'ground unknown');
		assertEqual(Logic.droneHeight(890, null), null, 'altitude unknown');
	},

	'a waypoint is above the ground under it or above the home'() {
		assertEqual(Logic.waypointHeight('TERRAIN', 890, 1200, 100), 1300, 'TERRAIN');
		assertEqual(Logic.waypointHeight('RELATIVE', 890, 1200, 100), 990, 'RELATIVE');
		assertEqual(Logic.waypointHeight('TERRAIN', 890, null, 100), null, 'ground unknown');
	},

	// --- How a drone is shown ---

	'model, symbol or point by the distance'() {
		const limits = { modelMaxDistanceM: 3000, iconMaxDistanceM: 30000 };
		assertEqual([10, 2999, 3000, 29999, 30000, 500000].map((d) => Logic.representation(d, false, limits)),
			['model', 'model', 'icon', 'icon', 'point', 'point'], 'in sight');
		assertEqual([10, 2999, 3000, 30000].map((d) => Logic.representation(d, true, limits)),
			['icon', 'icon', 'icon', 'point'], 'behind the terrain');
		assertEqual(Logic.representation(800, false, { modelMaxDistanceM: 500, iconMaxDistanceM: 900 }), 'icon', 'other limits');
	},

	'behind the terrain only when it is clearly nearer'() {
		assertEqual(Logic.isBehindTerrain(5000, 3000), true, 'a mountain between');
		assertEqual(Logic.isBehindTerrain(5000, 4950), false, 'standing on the ground');
		assertEqual(Logic.isBehindTerrain(5000, 7000), false, 'terrain behind it');
		assertEqual(Logic.isBehindTerrain(5000, null), false, 'sky behind it');
	},

	// --- Scale and camera ---

	'every zoom survives the way to 3D and back'() {
		for (let zoom = 5; zoom <= 19; zoom++) {
			const range = Logic.zoomToRange(zoom, 38.6, 700, 0.6);
			assertEqual(Logic.rangeToZoom(range, 38.6, 700, 0.6), zoom, `zoom ${zoom}`);
		}
		assertNear(Logic.zoomToRange(14, 0, 700, 2 * Math.atan(0.5)), 156543.034 / 16384 * 700, 0.01, 'range');
		assertEqual(Logic.rangeToZoom(0, 38.6, 700, 0.6), 19, 'nearest');
		assertEqual(Logic.rangeToZoom(1e9, 38.6, 700, 0.6), 2, 'furthest');
	},

	'the chase camera is 300 m behind and 120 m above, looking the way the drone flies'() {
		const behind = (heading) => Logic.cameraOffset(Logic.followAngles(Logic.FOLLOW_START, heading));
		const north = behind(0);
		assertNear(north.x, 0, 1e-6, 'north x');
		assertNear(north.y, -300, 1e-6, 'north y');
		assertNear(north.z, 120, 1e-6, 'north z');
		const east = behind(90);
		assertNear(east.x, -300, 1e-6, 'east x');
		assertNear(east.y, 0, 1e-6, 'east y');
	},

	'a chase camera the operator turned stays turned while the drone turns'() {
		const moved = Logic.cameraAngles({ x: 200, y: 0, z: 100 });
		const follow = Logic.followOf(moved, 350);
		const again = Logic.cameraOffset(Logic.followAngles(follow, 350));
		assertNear(again.x, 200, 1e-6, 'same x');
		assertNear(again.y, 0, 1e-6, 'same y');
		assertNear(again.z, 100, 1e-6, 'same z');
		const turned = Logic.cameraOffset(Logic.followAngles(follow, 80));
		assertNear(turned.x, 0, 1e-6, 'a quarter turn x');
		assertNear(turned.y, -200, 1e-6, 'a quarter turn y');
	},

	// --- Lines ---

	'a trail keeps one point a second within its time, at most 3000'() {
		const points = Array.from({ length: 50 }, (_, i) => ({ time: i * 200, altRel: 100 }));
		assertEqual(Logic.thinTrail(points, 2000, 8000).map((p) => p.time), [2000, 3000, 4000, 5000, 6000, 7000, 8000], 'thinned');
		const long = Array.from({ length: 4000 }, (_, i) => ({ time: i * 1000, altRel: 100 }));
		assertEqual(Logic.thinTrail(long, 0, Infinity).length, 3000, 'most');
		assertEqual(Logic.thinTrail(long, 0, Infinity).at(-1).time, 3999000, 'the newest are kept');
		assertEqual(Logic.thinTrail([{ time: 1, altRel: null }], 0, 9), [], 'without an altitude');
	},

	'a trail fades towards its old end in ten connected pieces'() {
		const pieces = Logic.trailPieces(Array.from({ length: 101 }, (_, i) => i), 0.8);
		assertEqual(pieces.length, 10, 'pieces');
		assertEqual([pieces[0].points[0], pieces[9].points.at(-1)], [0, 100], 'ends');
		pieces.slice(1).forEach((piece, i) => {
			assertEqual(piece.points[0], pieces[i].points.at(-1), `piece ${i + 1} starts where the one before ends`);
			if (!(piece.opacity > pieces[i].opacity)) {
				throw new Error('newer pieces are stronger');
			}
		});
		assertNear(pieces[9].opacity, 0.8, 1e-9, 'newest');
		assertEqual(Logic.trailPieces([1, 2, 3], 0.8).length, 2, 'short trail');
		assertNear(Logic.trailPieces([1, 2, 3], 0.8)[1].opacity, 0.8, 1e-9, 'short trail newest');
		assertEqual(Logic.trailPieces([1], 0.8), [], 'one point');
	},

	'a leg is divided every 100 m, its ends exact'() {
		const from = { lat: 38, lon: 39, alt: 100 };
		const to = { lat: 38.009, lon: 39, alt: 200 };
		const points = Logic.alongLeg(from, to);
		assertEqual(points.length, 12, 'points of 1001 m');
		assertEqual([points[0], points.at(-1)], [from, to].map(({ lat, lon, alt }) => ({ lat, lon, alt })), 'ends');
		assertEqual(Logic.alongLeg(from, { lat: 40, lon: 39, alt: 100 }).length, 60, 'a long leg');
		assertEqual(Logic.alongLeg(from, from).length, 2, 'no length');
	},

	// --- Terrain and imagery ---

	'ion is tried only with a token, then OpenStreetMap, then the built-in images'() {
		assertEqual(Logic.sourcePlan('sahte'), { terrain: ['ION', 'FLAT'], imagery: ['ION', 'OSM', 'NATURAL_EARTH'] }, 'token');
		[null, undefined, ''].forEach((token) => assertEqual(Logic.sourcePlan(token),
			{ terrain: ['FLAT'], imagery: ['OSM', 'NATURAL_EARTH'] }, 'no token'));
	},

	'the source in use is named with the reason of a flat ground'() {
		assertEqual(Logic.sourceText('FLAT', 'OSM', 'NO_TOKEN'),
			{ terrain: 'Arazi: düz (token yok)', imagery: 'Görüntü: OpenStreetMap' }, 'no token');
		assertEqual(Logic.sourceText('FLAT', 'NATURAL_EARTH', 'ION_FAILED').terrain, "Arazi: düz (ion'a ulaşılamadı)", 'ion');
		assertEqual(Logic.sourceText('ION', 'ION', null).terrain, 'Arazi: gerçek (Cesium ion)', 'real');
	},

	// --- Speed ---

	'below 20 frames a second for ten seconds is too slow'() {
		const frames = (ms, count) => Array.from({ length: count }, (_, i) => ({ at: i * ms, ms }));
		assertEqual(Logic.isTooSlow(frames(100, 101)), true, '10 fps');
		assertEqual(Logic.isTooSlow(frames(33, 304)), false, '30 fps');
		assertEqual(Logic.isTooSlow(frames(100, 50)), false, 'only five seconds');
		// A few long frames (tiles arriving) do not count, the median does.
		const mixed = frames(33, 304).map((frame, i) => (i % 5 === 0 ? { ...frame, ms: 400 } : frame));
		assertEqual(Logic.isTooSlow(mixed), false, 'spikes');
	},
};
