'use strict';

/*
 * Tests of static/js/sim-fault-logic.js (the test page's fault states and the map's "SİM ARIZASI" badges), run by
 * SimFaultLogicJsTest (GraalJS). Each entry of `tests` is one test; a thrown Error fails it.
 */
const Logic = globalThis.OtonomSimFaults;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

/** Turkish upper case without relying on the engine's locale data (ui.js uses toLocaleUpperCase('tr-TR')). */
const upper = (text) => text.replace(/i/g, 'İ').toUpperCase();

const NONE = { batteryDrain: false, batteryDrainFactor: 1, batteryCapacityLimited: false, batteryCapacityAh: 0,
	gpsLoss: false, lowRtlAltitude: false, rtlAltitudeM: 100, gpsSpoofing: false };
const DRAIN = { ...NONE, batteryDrain: true, batteryDrainFactor: 4 };

const tests = {
	'every fault is a row with its state'() {
		const rows = Logic.rows(DRAIN);
		assertEqual(rows.map((row) => row.key), ['batteryDrain', 'batteryCapacityLimited', 'gpsLoss', 'gpsSpoofing',
			'lowRtlAltitude'], 'keys');
		assertEqual(rows.map((row) => row.on), [true, false, false, false, false], 'on');
		assertEqual(rows.map((row) => row.state), ['Açık', 'Kapalı', 'Kapalı', 'Kapalı', 'Kapalı'], 'states');
		// "Batarya boşaltma ×4: AÇIK" on the test page.
		assertEqual(`${rows[0].label}: ${upper(rows[0].state)}`, 'Batarya boşaltma ×4: AÇIK', 'drain line');
	},

	'the values are in the labels only while the fault is on'() {
		const on = Logic.rows({ batteryDrain: true, batteryDrainFactor: 4, batteryCapacityLimited: true,
			batteryCapacityAh: 0.3, gpsLoss: true, lowRtlAltitude: true, rtlAltitudeM: 20, gpsSpoofing: true });
		assertEqual(on.map((row) => row.label), ['Batarya boşaltma ×4', 'Sınırlı batarya kapasitesi 0,3 Ah',
			'GPS kesik', 'GPS sahteciliği', 'Alçak eve dönüş irtifası 20 m'], 'labels on');
		assertEqual(Logic.rows(NONE).map((row) => row.label), ['Batarya boşaltma', 'Sınırlı batarya kapasitesi',
			'GPS kesik', 'GPS sahteciliği', 'Alçak eve dönüş irtifası'], 'labels off');
	},

	'an unknown parameter is neither on nor off'() {
		const rows = Logic.rows({ ...NONE, gpsLoss: null });
		assertEqual(rows[2].on, null, 'gps on');
		assertEqual(rows[2].state, 'Bilinmiyor', 'gps state');
		assertEqual(Logic.rows(null).map((row) => row.state), ['Bilinmiyor', 'Bilinmiyor', 'Bilinmiyor', 'Bilinmiyor',
			'Bilinmiyor'],
			'nothing read');
	},

	'each description says whether it lasts and how it goes off'() {
		Logic.FAULTS.forEach((fault) => {
			if (!fault.description.includes('Kalıcıdır')) {
				throw new Error(`${fault.key}: not said to last`);
			}
			if (!fault.description.includes(Logic.RESET_LABEL)) {
				throw new Error(`${fault.key}: the way to turn it off is missing`);
			}
		});
		if (!Logic.LINK_DROP_DESCRIPTION.includes('Geçicidir')) {
			throw new Error('the link drop is not said to be temporary');
		}
	},

	'the reset is named for what it does'() {
		assertEqual(Logic.RESET_LABEL, 'Tüm arızaları kapat ve bataryayı doldur', 'label');
	},

	'the badge names the first fault that is on'() {
		assertEqual(Logic.badgeText(DRAIN, upper), 'SİM ARIZASI: BOŞALTMA', 'drain');
		assertEqual(Logic.badgeText({ ...NONE, gpsLoss: true }, upper), 'SİM ARIZASI: GPS', 'gps');
		assertEqual(Logic.badgeText({ ...DRAIN, gpsLoss: true, lowRtlAltitude: true }, upper),
			'SİM ARIZASI: BOŞALTMA +2', 'more');
		assertEqual(Logic.badgeText({ ...NONE, gpsSpoofing: true }, upper), 'SİM ARIZASI: GPS SAHTE', 'spoofing');
	},

	'no badge while nothing is on or known'() {
		assertEqual(Logic.badgeText(NONE, upper), null, 'all off');
		assertEqual(Logic.badgeText(null, upper), null, 'outside the sim profile');
		assertEqual(Logic.badgeText({ ...NONE, batteryDrain: null }, upper), null, 'unknown');
		assertEqual(Logic.badgeTitle(NONE), '', 'title');
	},

	'one toggle per fault with a button, the capacity has none'() {
		assertEqual(Logic.TOGGLES.map((t) => t.key), ['batteryDrain', 'gpsLoss', 'gpsSpoofing', 'lowRtlAltitude'],
			'keys');
		assertEqual(upper(Logic.TOGGLES[0].offText), 'BATARYAYI BOŞALT', 'drain off text');
		assertEqual(upper(Logic.TOGGLES[0].onText), 'BOŞALTMAYI DURDUR', 'drain on text');
		assertEqual([Logic.TOGGLES[1].offText, Logic.TOGGLES[1].onText], ['GPS kes', 'GPS\'i aç'], 'gps texts');
	},

	'an off toggle is a ghost button that turns its fault on'() {
		const drain = Logic.TOGGLES[0];
		const view = Logic.toggleView(drain, NONE, { link: 'ONLINE' });
		assertEqual([view.on, view.text, view.disabled, view.sending], [false, 'Bataryayı boşalt', false, false], 'view');
		assertEqual(view.action, { type: 'FAULT_BATTERY_DRAIN' }, 'action');
	},

	'an on toggle is lit and turns only its fault off'() {
		const [drain, gps, spoof, low] = Logic.TOGGLES;
		const view = Logic.toggleView(drain, DRAIN, { link: 'ONLINE' });
		assertEqual([view.on, view.text, view.disabled], [true, 'Boşaltmayı durdur', false], 'drain');
		assertEqual(view.action, { type: 'FAULT_BATTERY_DRAIN_OFF' }, 'drain off');
		// GPS: one button for both, FAULT_GPS_LOSS with enabled true / false.
		assertEqual(Logic.toggleView(gps, NONE, { link: 'ONLINE' }).action,
			{ type: 'FAULT_GPS_LOSS', params: { enabled: true } }, 'gps on');
		assertEqual(Logic.toggleView(gps, { ...NONE, gpsLoss: true }, { link: 'ONLINE' }).action,
			{ type: 'FAULT_GPS_LOSS', params: { enabled: false } }, 'gps off');
		// GPS spoofing: one button, FAULT_GPS_SPOOF with enabled true / false (FAULT_RESET turns it off too).
		assertEqual(Logic.toggleView(spoof, NONE, { link: 'ONLINE' }).action,
			{ type: 'FAULT_GPS_SPOOF', params: { enabled: true } }, 'spoof on');
		const spoofOn = Logic.toggleView(spoof, { ...NONE, gpsSpoofing: true }, { link: 'ONLINE' });
		assertEqual([spoofOn.on, spoofOn.text, spoofOn.action], [true, 'Sahteciliği durdur',
			{ type: 'FAULT_GPS_SPOOF', params: { enabled: false } }], 'spoof off');
		// An older adapter does not read the glitch parameters: unknown, the button says why it is disabled.
		const older = Logic.toggleView(spoof, { ...NONE, gpsSpoofing: null }, { link: 'ONLINE' });
		assertEqual([older.disabled, older.title], [true, 'Adaptör bu arızanın SITL parametresini okuyamadı'], 'spoof unknown');
		// Low RTL altitude: on is an RTL altitude of 20 m + RTL, off is the drone's own staggered altitude without RTL.
		assertEqual(Logic.toggleView(low, NONE, { link: 'ONLINE' }).action, { type: 'FAULT_LOW_ALTITUDE' }, 'low on');
		assertEqual(Logic.toggleView(low, { ...NONE, lowRtlAltitude: true }, { link: 'ONLINE' }).action,
			{ type: 'FAULT_LOW_ALTITUDE_OFF' }, 'low off');
	},

	'a toggle on its way is disabled and says it is applied'() {
		const view = Logic.toggleView(Logic.TOGGLES[0], NONE, { link: 'ONLINE', pending: { want: true } });
		assertEqual([view.text, view.disabled, view.sending, view.action], ['Uygulanıyor…', true, true, null], 'view');
		assertEqual(upper(view.text), 'UYGULANIYOR…', 'upper');
	},

	'without simFaults every button waits for the adapter'() {
		Logic.TOGGLES.forEach((toggle) => {
			const view = Logic.toggleView(toggle, null, { link: 'ONLINE' });
			assertEqual([view.disabled, view.title, view.action], [true, 'Adaptörden durum bekleniyor', null], toggle.key);
		});
		const drop = Logic.linkDropView(null, { until: null, now: 0, link: 'ONLINE', seconds: 5 });
		assertEqual([drop.disabled, drop.title], [true, 'Adaptörden durum bekleniyor'], 'link drop');
	},

	'a disabled toggle says why'() {
		const drain = Logic.TOGGLES[0];
		assertEqual(Logic.toggleView(drain, NONE, { link: 'STALE' }).title, Logic.NOT_ONLINE_TITLE, 'stale');
		const unknown = Logic.toggleView(drain, { ...NONE, batteryDrain: null }, { link: 'ONLINE' });
		assertEqual(unknown.disabled, true, 'unknown disabled');
		if (!unknown.title) {
			throw new Error('an unknown parameter gives no reason');
		}
	},

	'a command holds its button until simFaults shows the state it asked for'() {
		const pending = { want: true, status: 'PENDING', acceptedAt: null };
		assertEqual(Logic.settled(pending, NONE, 'batteryDrain', 0), false, 'pending');
		const accepted = { ...pending, status: 'ACCEPTED', acceptedAt: 1000 };
		assertEqual(Logic.settled(accepted, NONE, 'batteryDrain', 2000), false, 'accepted, not read yet');
		assertEqual(Logic.settled(accepted, DRAIN, 'batteryDrain', 2000), true, 'read');
		assertEqual(Logic.settled(accepted, NONE, 'batteryDrain', 1000 + Logic.SETTLE_MS), true, 'gave up waiting');
		assertEqual(Logic.settled({ ...pending, status: 'TIMEOUT' }, NONE, 'batteryDrain', 0), true, 'failed');
		assertEqual(Logic.settled({ want: false, status: 'ACCEPTED', acceptedAt: 0 }, NONE, 'batteryDrain', 1), true,
			'turned off');
	},

	'the link drop counts down and ends early on a click'() {
		const view = Logic.linkDropView(NONE, { until: 10000, now: 6200, link: 'LOST', seconds: 5 });
		assertEqual([view.on, view.text, view.countdown, view.disabled], [true, 'Bağlantı kesik', '4 sn', false], 'on');
		assertEqual(`${upper(view.text)} · ${view.countdown}`, 'BAĞLANTI KESİK · 4 sn', 'label');
		assertEqual(view.action, { type: 'FAULT_LINK_DROP_OFF' }, 'ends early, also while LOST');
		const off = Logic.linkDropView(NONE, { until: 10000, now: 10000, link: 'ONLINE', seconds: 15 });
		assertEqual([off.on, off.text, off.countdown], [false, 'Bağlantıyı kes', null], 'over');
		assertEqual(off.action, { type: 'FAULT_LINK_DROP', params: { seconds: 15 } }, 'starts');
		assertEqual(Logic.linkDropView(NONE, { until: null, now: 0, link: 'STALE', seconds: 5 }).disabled, true,
			'not online');
		assertEqual(Logic.linkDropRemaining(10000, 9999), 1, 'rounds up');
	},

	'a link drop in effect is found in the drone\'s commands'() {
		const drop = { type: 'FAULT_LINK_DROP', status: 'ACCEPTED', params: { seconds: 30 },
			completedAt: '2026-12-26T10:00:00Z' };
		const until = Date.parse('2026-12-26T10:00:30Z');
		assertEqual(Logic.linkDropUntil([drop]), until, 'drop');
		assertEqual(Logic.linkDropUntil([{ type: 'RTL', status: 'ACCEPTED', completedAt: '2026-12-26T10:00:05Z' },
			drop]), until, 'other commands');
		assertEqual(Logic.linkDropUntil([{ type: 'FAULT_LINK_DROP_OFF', status: 'ACCEPTED',
			completedAt: '2026-12-26T10:00:05Z', params: {} }, drop]), null, 'ended early');
		assertEqual(Logic.linkDropUntil([{ type: 'FAULT_RESET', status: 'ACCEPTED',
			completedAt: '2026-12-26T10:00:05Z', params: {} }, drop]), null, 'reset');
		assertEqual(Logic.linkDropUntil([{ ...drop, status: 'FAILED' }]), null, 'not accepted');
		assertEqual(Logic.linkDropUntil([]), null, 'none');
	},

	'a limited pack shows a warning with a fix link'() {
		assertEqual(Logic.capacityWarning(NONE, { link: 'ONLINE' }), null, 'unlimited');
		assertEqual(Logic.capacityWarning(null, { link: 'ONLINE' }), null, 'unknown');
		const limited = { ...NONE, batteryCapacityLimited: true, batteryCapacityAh: 0.3 };
		const warning = Logic.capacityWarning(limited, { link: 'ONLINE' });
		assertEqual(warning.text, 'Sınırlı batarya kapasitesi 0,3 Ah', 'text');
		assertEqual(warning.action, { type: 'FAULT_BATTERY_CAPACITY_OFF' }, 'fix');
		assertEqual(Logic.capacityWarning(limited, { link: 'STALE' }).action, null, 'not online');
		assertEqual(Logic.capacityWarning(limited, { link: 'ONLINE', pending: { want: false } }).sending, true, 'sending');
	},

	'the badge title lists every fault that is on'() {
		const title = Logic.badgeTitle({ ...DRAIN, gpsLoss: true });
		if (!title.includes('Batarya boşaltma ×4, GPS kesik') || !title.includes(Logic.RESET_LABEL)) {
			throw new Error(`title: ${title}`);
		}
	},
};
