'use strict';

/*
 * The GPS spoofing badge of the card and the list row (docs/design/gps-sahteciligi.md, section 5), from the core's
 * live state gpsSpoofing: { level ('WARNING' | 'CRITICAL'), title, symptoms: [{ code, text }] }, null while there
 * is no symptom. The core works out every threshold; this only words the badge. No DOM, so it can be tested on its
 * own (src/test/resources/js/gps-spoof-logic.test.js, run by GpsSpoofLogicJsTest). Exposed as window.OtonomGpsSpoof
 * (globalThis.OtonomGpsSpoof outside a browser).
 */
(function (root) {
	/** Badge text per level (upper-cased by the caller's Turkish upper case); --warn / --crit outline. */
	const LEVELS = {
		WARNING: { text: 'GPS şüpheli', kind: 'warn' },
		CRITICAL: { text: 'GPS sahteciliği', kind: 'crit' },
	};
	const TITLES = { WARNING: 'GPS sahteciliği şüphesi', CRITICAL: 'GPS sahteciliği olası' };
	const NO_ACTION = 'Otomatik eylem yok; konumu başka bir kaynakla (görsel, hava hızı, barometre) doğrulayın.';

	/**
	 * { text, kind ('warn' | 'crit'), title } of the badge, or null when nothing is to be shown (no symptom, an
	 * unknown level). upper: the Turkish upper-case function (ui.js Ui.upper).
	 */
	function badge(gpsSpoofing, upper) {
		const level = LEVELS[gpsSpoofing?.level];
		if (!level) {
			return null;
		}
		return { text: upper(level.text), kind: level.kind, title: title(gpsSpoofing) };
	}

	/**
	 * The tooltip: "GPS sahteciliği olası · 2 belirti: <symptom>; <symptom>. Otomatik eylem yok; …". The symptoms
	 * come with their values as the core wrote them.
	 */
	function title(gpsSpoofing) {
		const symptoms = (gpsSpoofing?.symptoms ?? []).map((symptom) => symptom.text).filter(Boolean);
		const head = gpsSpoofing?.title || TITLES[gpsSpoofing?.level] || 'GPS sahteciliği';
		const list = symptoms.length > 0 ? `${symptoms.length} belirti: ${symptoms.join('; ')}` : 'belirti yok';
		return `${head} · ${list}. ${NO_ACTION}`;
	}

	root.OtonomGpsSpoof = { LEVELS, TITLES, NO_ACTION, badge, title };
})(typeof window !== 'undefined' ? window : globalThis);
