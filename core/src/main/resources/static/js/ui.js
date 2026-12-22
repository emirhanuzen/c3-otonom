'use strict';

/*
 * Pieces shared by the map (index.html) and the test page (test.html), exposed as window.OtonomUi:
 *
 * - Shape coded status icons (docs/DESIGN.md: color never carries meaning alone):
 *   ok = filled circle (green), warn = triangle (orange), crit = diamond (red),
 *   pending = hollow circle (gray), off = dash (dim, also "unknown"). The SVG symbols are put
 *   into the page once; statusIcon(kind) returns the markup that uses them.
 * - color(token): the current value of a color token of map.css (e.g. "--crit"), for the map
 *   layers that Leaflet draws as SVG attributes, where var() does not work.
 * - upper(text): the text of buttons, labels and badges in Turkish upper case (i -> İ). DESIGN.md 3: never by
 *   CSS text-transform.
 * - Number formatting with the unit next to the value (mono and tabular via the .num class).
 *
 * Loaded before the page's other scripts and after theme.js.
 */
window.OtonomUi = (() => {
	const KINDS = ['ok', 'warn', 'crit', 'pending', 'off'];

	const SPRITE = `
		<symbol id="s-ok" viewBox="0 0 12 12"><circle cx="6" cy="6" r="4.5"/></symbol>
		<symbol id="s-warn" viewBox="0 0 12 12"><path d="M6 1.2 L11.2 10.6 H0.8 Z"/></symbol>
		<symbol id="s-crit" viewBox="0 0 12 12"><path d="M6 0.6 L11.4 6 L6 11.4 L0.6 6 Z"/></symbol>
		<symbol id="s-pending" viewBox="0 0 12 12"><circle cx="6" cy="6" r="4" fill="none" stroke="currentColor" stroke-width="1.6"/></symbol>
		<symbol id="s-off" viewBox="0 0 12 12"><path d="M2.5 6 H9.5" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></symbol>`;

	function injectSprite() {
		if (document.getElementById('s-ok')) {
			return;
		}
		const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
		svg.setAttribute('width', '0');
		svg.setAttribute('height', '0');
		svg.setAttribute('aria-hidden', 'true');
		svg.style.position = 'absolute';
		svg.innerHTML = `<defs>${SPRITE}</defs>`;
		document.body.prepend(svg);
	}

	if (document.body) {
		injectSprite();
	} else {
		document.addEventListener('DOMContentLoaded', injectSprite, { once: true });
	}

	/** Status of a drone's link: ONLINE ok, STALE warn, LOST crit, anything else off. */
	const LINK_KINDS = { ONLINE: 'ok', STALE: 'warn', LOST: 'crit' };
	/** Alarm severity. */
	const SEVERITY_KINDS = { CRITICAL: 'crit', WARNING: 'warn' };

	/** The icon's markup; title is read by screen readers and shown on hover. */
	function statusIcon(kind, title = '') {
		const k = KINDS.includes(kind) ? kind : 'off';
		const label = title ? ` role="img" aria-label="${escapeHtml(title)}"` : ' aria-hidden="true"';
		return `<svg class="status-icon s-${k}"${label}><use href="#s-${k}"/></svg>`;
	}

	/** Puts the icon into element (replacing what it had), so the element can be updated in place. */
	function setStatusIcon(element, kind, title = '') {
		const k = KINDS.includes(kind) ? kind : 'off';
		if (element.dataset.kind !== k || element.dataset.title !== title) {
			element.innerHTML = statusIcon(k, title);
			element.dataset.kind = k;
			element.dataset.title = title;
		}
	}

	const colorCache = new Map();

	/** A color token's value; cached per theme (theme.js clears the cache on change). */
	function color(token) {
		const theme = document.documentElement.dataset.theme ?? 'dark';
		const key = `${theme}${token}`;
		if (!colorCache.has(key)) {
			colorCache.set(key, getComputedStyle(document.documentElement).getPropertyValue(token).trim());
		}
		return colorCache.get(key);
	}

	function upper(text) {
		return String(text).toLocaleUpperCase('tr-TR');
	}

	function formatNumber(value, digits) {
		return value == null || !Number.isFinite(value) ? null : value.toLocaleString('tr-TR', {
			minimumFractionDigits: digits,
			maximumFractionDigits: digits,
		});
	}

	/** `<span class="num">98</span> <span class="unit">m</span>`, or a dim dash when unknown. */
	function numHtml(value, digits, unit) {
		const text = formatNumber(value, digits);
		if (text === null) {
			return '<span class="num unknown">—</span>';
		}
		return `<span class="num">${text}</span>${unit ? `<span class="unit">${unit}</span>` : ''}`;
	}

	function escapeHtml(value) {
		return String(value).replace(/[&<>"']/g, (c) => ({
			'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
		})[c]);
	}

	return {
		LINK_KINDS,
		SEVERITY_KINDS,
		statusIcon,
		setStatusIcon,
		color,
		upper,
		formatNumber,
		numHtml,
		escapeHtml,
	};
})();
