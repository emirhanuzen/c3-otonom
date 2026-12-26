'use strict';

/*
 * Tests of static/js/conflict-logic.js (texts and rules of the collision warning between two drones), run by
 * ConflictLogicJsTest (GraalJS). Each entry of `tests` is one test; a thrown Error fails it.
 */
const Logic = globalThis.OtonomConflict;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

const NOW = Date.parse('2026-12-26T10:00:10Z');
const label = (droneId) => `IHA-${droneId}`;

const ALARM = { id: 41, droneId: 1, peerDroneId: 2, type: 'COLLISION_RISK', severity: 'CRITICAL', active: true,
	acknowledged: false, message: '18 sn içinde 35 m yatay, 5 m dikey yaklaşacak (şu an 790 m / 6 m)',
	clearedAt: null };

const CONFLICT = { droneId: 1, peerDroneId: 2, alarmId: 41, severity: 'CRITICAL', tCpaS: 18.2, tLosS: 12.3,
	horizontalM: 790.4, verticalM: 6.2, cpaHorizontalM: 35.1, cpaVerticalM: 4.6,
	cpa1: { lat: 38.60, lon: 39.30, altMsl: 1000 }, cpa2: { lat: 38.62, lon: 39.34, altMsl: 1005 },
	stale: false, computedAt: '2026-12-26T10:00:10Z' };

const tests = {
	'the title names both drones and the live seconds'() {
		assertEqual(Logic.title(ALARM, CONFLICT, label), 'IHA-1 ↔ IHA-2 · Çarpışma riski 18 sn', 'live');
		assertEqual(Logic.title(ALARM, { ...CONFLICT, tCpaS: 0.4 }, label), 'IHA-1 ↔ IHA-2 · Çarpışma riski · geçiyor', 'passing');
		assertEqual(Logic.title(ALARM, { ...CONFLICT, tCpaS: 0 }, label), 'IHA-1 ↔ IHA-2 · Çarpışma riski · geçiyor',
			'passed');
	},

	'without a feed or with stale data the title has no seconds'() {
		assertEqual(Logic.title(ALARM, undefined, label), 'IHA-1 ↔ IHA-2 · Çarpışma riski', 'no feed');
		assertEqual(Logic.title(ALARM, { ...CONFLICT, stale: true }, label), 'IHA-1 ↔ IHA-2 · Çarpışma riski', 'stale');
		assertEqual(Logic.title(ALARM, CONFLICT, label, true), 'IHA-1 ↔ IHA-2 · Çarpışma riski', 'latched');
	},

	'the seconds are whole and never zero while approaching'() {
		assertEqual(Logic.title(ALARM, { ...CONFLICT, tCpaS: 0.6 }, label), 'IHA-1 ↔ IHA-2 · Çarpışma riski 1 sn', '0.6');
		assertEqual(Logic.title(ALARM, { ...CONFLICT, tCpaS: 29.5 }, label), 'IHA-1 ↔ IHA-2 · Çarpışma riski 30 sn',
			'29.5');
	},

	'the detail line tells the distance now and at the closest approach'() {
		assertEqual(Logic.detail(CONFLICT, NOW), 'Şu an 790 m / 6 m · en yakın 35 m yatay, 5 m dikey', 'live');
		assertEqual(Logic.detail({ ...CONFLICT, tCpaS: 0 }, NOW), 'Şu an 790 m / 6 m · yaklaşma geçiyor', 'passing');
		assertEqual(Logic.detail(undefined, NOW), null, 'no feed: the stored message');
	},

	'stale data says how old it is'() {
		const stale = { ...CONFLICT, stale: true, computedAt: '2026-12-26T10:00:04Z' };
		assertEqual(Logic.detail(stale, NOW), 'Şu an 790 m / 6 m · en yakın 35 m yatay, 5 m dikey · son veri: 6 sn önce',
			'detail');
		assertEqual(Logic.lineLabel(stale, NOW), '790 m · Δ6 m · son veri: 6 sn önce', 'line');
		assertEqual(Logic.approachLabel(stale, NOW), 'Tahmini yaklaşma 18 sn · 35 m / 5 m · son veri: 6 sn önce',
			'approach');
	},

	'the map labels'() {
		assertEqual(Logic.lineLabel(CONFLICT, NOW), '790 m · Δ6 m', 'line');
		assertEqual(Logic.approachLabel(CONFLICT, NOW), 'Tahmini yaklaşma 18 sn · 35 m / 5 m', 'approach');
	},

	'the selected drone card names the other drone'() {
		assertEqual(Logic.cardLine(ALARM, CONFLICT, 1, label), 'Çarpışma riski: IHA-2 · 18 sn', 'low');
		assertEqual(Logic.cardLine(ALARM, CONFLICT, 2, label), 'Çarpışma riski: IHA-1 · 18 sn', 'high');
		assertEqual(Logic.cardLine(ALARM, { ...CONFLICT, tCpaS: 0 }, 2, label), 'Çarpışma riski: IHA-1 · geçiyor', 'passing');
		assertEqual(Logic.cardLine(ALARM, undefined, 1, label), 'Çarpışma riski: IHA-2', 'no feed');
	},

	'a pair alarm belongs to both drones'() {
		assertEqual(Logic.involves(ALARM, 1), true, 'low');
		assertEqual(Logic.involves(ALARM, 2), true, 'high');
		assertEqual(Logic.involves(ALARM, 3), false, 'other');
		assertEqual(Logic.involves({ id: 7, droneId: 3, type: 'LOW_BATTERY' }, 3), true, 'one drone');
		assertEqual(Logic.isPair({ id: 7, droneId: 3, type: 'LOW_BATTERY' }), false, 'older core: no peerDroneId');
		assertEqual(Logic.peerOf(ALARM, 2), 1, 'peer');
	},

	'only pairs with an active alarm are drawn'() {
		const alarms = new Map([[41, ALARM]]);
		assertEqual(Logic.drawable([CONFLICT], alarms).length, 1, 'active');
		assertEqual(Logic.drawable([CONFLICT], new Map()).length, 0, 'no alarm');
		assertEqual(Logic.drawable([CONFLICT], new Map([[41, { ...ALARM, active: false }]])).length, 0, 'cleared');
		assertEqual(Logic.drawable(null, alarms).length, 0, 'no list');
	},

	'the predicted approach is drawn only before it is reached'() {
		assertEqual(Logic.showsApproach(CONFLICT), true, 'approaching');
		assertEqual(Logic.showsApproach({ ...CONFLICT, tCpaS: 0 }), false, 'passing');
		assertEqual(Logic.showsApproach({ ...CONFLICT, cpa1: null }), false, 'no point');
		const point = Logic.approachPoint(CONFLICT);
		assertEqual([Math.round(point.lat * 100) / 100, Math.round(point.lon * 100) / 100], [38.61, 39.32], 'midpoint');
	},

	'a cleared unacknowledged collision alarm that was critical stays latched'() {
		const cleared = { ...ALARM, active: false, clearedAt: '2026-12-26T10:00:05Z' };
		assertEqual(Logic.latchesOnClear(cleared, false), true, 'cleared critical');
		assertEqual(Logic.latchesOnClear({ ...cleared, severity: 'WARNING' }, true), true, 'was critical');
		assertEqual(Logic.latchesOnClear({ ...cleared, severity: 'WARNING' }, false), false, 'only ever a warning');
		assertEqual(Logic.latchesOnClear({ ...cleared, acknowledged: true }, true), false, 'acknowledged');
		assertEqual(Logic.latchesOnClear({ ...cleared, type: 'LOW_BATTERY' }, true), false, 'other type');
		assertEqual(Logic.latchesOnClear(ALARM, true), false, 'still active');
	},

	'a confirmation lists the conflicts and offers to send higher'() {
		const conflicts = [
			{ droneId: 3, peerDroneId: 2, kind: 'CIRCLE', distanceM: 40, verticalM: 0, raiseM: 30, raisedClear: true,
				message: "IHA-2'nin bekleme dairesine 40 m, aynı irtifa" },
			{ droneId: 3, peerDroneId: 4, kind: 'TARGET', distanceM: 90, verticalM: 15, raiseM: 30, raisedClear: false,
				message: "IHA-4'ün hedefine 90 m, irtifa farkı 15 m" },
		];
		assertEqual(Logic.commandWarnings(conflicts), ["Çakışma uyarısı: IHA-2'nin bekleme dairesine 40 m, aynı irtifa",
			"Çakışma uyarısı: IHA-4'ün hedefine 90 m, irtifa farkı 15 m"], 'lines');
		assertEqual(Logic.commandWarnings(conflicts.slice(0, 1), label),
			["Çakışma uyarısı (IHA-3): IHA-2'nin bekleme dairesine 40 m, aynı irtifa"], 'with the drone');
		assertEqual(Logic.raiseLabel(conflicts), '+30 m irtifayla gönder', 'label');
		assertEqual(Logic.raiseNote(conflicts, label), '+30 m ile de IHA-4 aynı irtifa bandında kalır', 'note');
		assertEqual(Logic.raiseNote(conflicts.slice(0, 1), label), null, 'all cleared');
		assertEqual(Logic.raiseOffsets([...conflicts, { ...conflicts[0], droneId: 5 }]), { 3: 30, 5: 30 }, 'offsets');
		assertEqual(Logic.raisedGoto({ lat: 38.6, lon: 39.3, alt: 100 }, conflicts, 500),
			{ lat: 38.6, lon: 39.3, alt: 130 }, 'goto');
		assertEqual(Logic.raisedGoto({ lat: 38.6, lon: 39.3, alt: 490 }, conflicts, 500).alt, 500, 'capped');
	},

	'without conflicts a confirmation stays as it was'() {
		assertEqual(Logic.commandWarnings([]), [], 'no lines');
		assertEqual(Logic.commandWarnings(undefined), [], 'an older core');
		assertEqual(Logic.raiseLabel([]), null, 'no button');
		assertEqual(Logic.raiseNote([], label), null, 'no note');
	},

	'on reload only a recent cleared critical alarm latches'() {
		const cleared = { ...ALARM, active: false, clearedAt: '2026-12-26T09:30:00Z' };
		assertEqual(Logic.latchesOnLoad(cleared, NOW), true, '30 min ago');
		assertEqual(Logic.latchesOnLoad({ ...cleared, clearedAt: '2026-12-26T08:00:00Z' }, NOW), false, '2 h ago');
		assertEqual(Logic.latchesOnLoad({ ...cleared, severity: 'WARNING' }, NOW), false, 'warning');
	},
};
