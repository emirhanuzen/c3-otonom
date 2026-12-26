'use strict';

/*
 * Tests of static/js/impact-logic.js (texts of the estimated impact point on the map), run by ImpactLogicJsTest
 * (GraalJS). Each entry of `tests` is one test; a thrown Error fails it.
 */
const Logic = globalThis.OtonomImpact;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

const POINT = { lat: 38.68, lon: 39.3, radiusM: 300, insideZone: false, zoneName: null, distanceM: 2300,
	secondsToImpact: 131 };

function state(returnBattery) {
	return { droneId: 1, returnBattery };
}

const tests = {
	'only an unreachable home with a point is drawn'() {
		assertEqual(Logic.impactOf(state({ unreachable: true, impactPoint: POINT })), POINT, 'unreachable');
		assertEqual(Logic.impactOf(state({ unreachable: false, impactPoint: POINT })), null, 'reachable');
		assertEqual(Logic.impactOf(state({ unreachable: true, impactPoint: null })), null, 'no point');
		assertEqual(Logic.impactOf(state(null)), null, 'on the ground');
		assertEqual(Logic.impactOf(state({ unreachable: true })), null, 'older core');
		assertEqual(Logic.impactOf(state({ unreachable: true, impactPoint: { ...POINT, lat: null } })), null, 'no lat');
	},

	'the label says it is an estimate with its radius'() {
		assertEqual(Logic.label(POINT), 'Tahmini düşme ±300 m', 'label');
	},

	'the time is rounded to 5 s'() {
		assertEqual(Logic.formatTime(131), 'yaklaşık 2 dk 10 sn sonra', '131 s');
		assertEqual(Logic.formatTime(118), 'yaklaşık 2 dk sonra', '118 s');
		assertEqual(Logic.formatTime(44), 'yaklaşık 45 sn sonra', '44 s');
		assertEqual(Logic.formatTime(-3), 'yaklaşık 0 sn sonra', 'negative');
	},

	'distances in metres below 1 km, else in km with a comma'() {
		assertEqual(Logic.formatDistance(850.4), '850 m', 'metres');
		assertEqual(Logic.formatDistance(2300), '2,3 km', 'km');
		assertEqual(Logic.formatDistance(1000), '1,0 km', '1 km');
	},

	'the selected drone also gets distance, time and the zone'() {
		assertEqual(Logic.detailLines(POINT), ['Tahmini düşme ±300 m', '2,3 km ileride, yaklaşık 2 dk 10 sn sonra'],
			'outside');
		assertEqual(Logic.detailLines({ ...POINT, insideZone: true, zoneName: 'Elazığ Havaalanı' })[2],
			'Yasak bölgede: Elazığ Havaalanı', 'inside');
	},

	'the label goes right unless the card is in the way, and above the card when the X is under it'() {
		const size = { width: 200, height: 50 };
		// The card at the bottom middle of a 1300 x 700 map.
		const card = { left: 470, top: 500, right: 1190, bottom: 700 };
		assertEqual(Logic.labelPlacement(300, 200, size, []).side, 'right', 'nothing in the way');
		assertEqual(Logic.labelPlacement(300, 200, size, [card]).side, 'right', 'card far away');
		// X just left of the card, at its height: the right side runs into it, the left one is free.
		assertEqual(Logic.labelPlacement(400, 560, size, [card]), { side: 'left', offset: [-10, 0] }, 'beside the card');
		// X just above the card's top edge, near its left end: right and left reach into it, top is free.
		assertEqual(Logic.labelPlacement(520, 490, size, [card]), { side: 'top', offset: [0, -10] }, 'above the card');
		// The X itself under the card: no side is free, the label is lifted above the card's top edge (500 - 650 - 10).
		assertEqual(Logic.labelPlacement(800, 650, size, [card]), { side: 'top', offset: [0, -160] }, 'under the card');
		assertEqual(Logic.labelOffset('left'), [-10, 0], 'left offset');
		assertEqual(Logic.labelOffset('top'), [0, -10], 'top offset');
	},

	'the title says it is only an estimate and nothing is done'() {
		const title = Logic.title({ ...POINT, insideZone: true, zoneName: 'Elazığ Havaalanı' });
		['Tahmini düşme noktası (yalnız tahmin)', '±300 m', 'Elazığ Havaalanı', 'Otomatik eylem yok']
			.forEach((part) => {
				if (!title.includes(part)) {
					throw new Error(`title lacks "${part}": ${title}`);
				}
			});
	},
};
