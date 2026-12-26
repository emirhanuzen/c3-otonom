'use strict';

/*
 * Tests of static/js/gps-spoof-logic.js (the GPS spoofing badge of the card and the list row), run by
 * GpsSpoofLogicJsTest (GraalJS). Each entry of `tests` is one test; a thrown Error fails it.
 */
const Logic = globalThis.OtonomGpsSpoof;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

/** Turkish upper case without relying on the engine's locale data (ui.js uses toLocaleUpperCase('tr-TR')). */
const upper = (text) => text.replace(/i/g, 'İ').toUpperCase();

const JUMP = { code: 'POSITION_JUMP', text: 'Konum sıçraması: 400 m / 1,0 sn (en fazla 83 m)' };
const EKF = { code: 'EKF_REJECTION', text: 'EKF GPS\'i reddediyor: varyans 0,95 (en fazla 0,80)' };

const tests = {
	'nothing is shown while there is no symptom'() {
		assertEqual(Logic.badge(null, upper), null, 'no symptom');
		assertEqual(Logic.badge(undefined, upper), null, 'older core');
		assertEqual(Logic.badge({ level: 'INFO', symptoms: [JUMP] }, upper), null, 'unknown level');
	},

	'one symptom is a warning badge'() {
		const badge = Logic.badge({ level: 'WARNING', title: 'GPS sahteciliği şüphesi', symptoms: [JUMP] }, upper);
		assertEqual([badge.text, badge.kind], ['GPS ŞÜPHELİ', 'warn'], 'badge');
		assertEqual(badge.title, 'GPS sahteciliği şüphesi · 1 belirti: Konum sıçraması: 400 m / 1,0 sn (en fazla 83 m). '
			+ Logic.NO_ACTION, 'title');
	},

	'several symptoms are a critical badge listing every one'() {
		const badge = Logic.badge({ level: 'CRITICAL', title: 'GPS sahteciliği olası', symptoms: [JUMP, EKF] }, upper);
		assertEqual([badge.text, badge.kind], ['GPS SAHTECİLİĞİ', 'crit'], 'badge');
		assertEqual(badge.title, `GPS sahteciliği olası · 2 belirti: ${JUMP.text}; ${EKF.text}. ${Logic.NO_ACTION}`,
			'title');
	},

	'the title falls back to the level when the core sent none'() {
		assertEqual(Logic.title({ level: 'CRITICAL', symptoms: [] }),
			`GPS sahteciliği olası · belirti yok. ${Logic.NO_ACTION}`, 'no title');
		assertEqual(Logic.title({ level: 'WARNING' }).startsWith('GPS sahteciliği şüphesi · belirti yok.'), true,
			'no symptoms list');
	},

	'no automatic action is promised'() {
		if (!Logic.NO_ACTION.startsWith('Otomatik eylem yok')) {
			throw new Error('the tooltip must say nothing is done automatically');
		}
	},
};
