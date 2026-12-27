'use strict';

/*
 * Shell of the map page (index.html): the top bar's clock, the icon rail and its
 * single drawer, the theme buttons of "Katmanlar" and the Esc/F/G/B/O/A keys. map.js fills
 * the drawer panes and reacts to the drawer through window.OtonomLayout.
 *
 * Clicking a rail icon opens its drawer next to the rail; clicking it again closes
 * it; only one drawer is open at a time. Esc closes the drawer unless a map mode
 * (GOTO target, zone drawing, mission editing) is active: that mode's own Esc
 * handler ends it first.
 */
window.OtonomLayout = (() => {
	const Theme = window.OtonomTheme;
	const drawerEl = document.querySelector('.drawer');
	const titleEl = drawerEl.querySelector('.drawer-title');
	const panes = [...drawerEl.querySelectorAll('.drawer-pane')];
	const toggles = [...document.querySelectorAll('[data-drawer]')];
	const listeners = [];
	let current = null;
	let escapeGuard = () => false;

	// --- Drawer ------------------------------------------------------------------------

	function open(name) {
		const pane = panes.find((p) => p.dataset.pane === name);
		if (!pane) {
			return;
		}
		current = name;
		panes.forEach((p) => {
			p.hidden = p !== pane;
		});
		titleEl.textContent = pane.dataset.title;
		drawerEl.hidden = false;
		drawerEl.querySelector('.drawer-body').scrollTop = 0;
		changed();
	}

	function close() {
		if (current === null) {
			return;
		}
		current = null;
		drawerEl.hidden = true;
		changed();
	}

	function toggle(name) {
		if (current === name) {
			close();
		} else {
			open(name);
		}
	}

	function changed() {
		document.body.classList.toggle('drawer-open', current !== null);
		toggles.forEach((button) => {
			const active = button.dataset.drawer === current;
			button.classList.toggle('active', active);
			button.setAttribute('aria-pressed', String(active));
		});
		listeners.forEach((listener) => listener(current));
	}

	toggles.forEach((button) => button.addEventListener('click', () => toggle(button.dataset.drawer)));
	drawerEl.querySelector('.drawer-close').addEventListener('click', close);

	/** How far (px) the open drawer reaches into the map from its left edge; 0 when closed. */
	function coveredLeftPx(mapEl) {
		if (current === null) {
			return 0;
		}
		return Math.max(0, drawerEl.getBoundingClientRect().right - mapEl.getBoundingClientRect().left);
	}

	// --- Clock -------------------------------------------------------------------------

	const utcEl = document.querySelector('.clock-utc');
	const localEl = document.querySelector('.clock-local');
	const pad = (n) => String(n).padStart(2, '0');

	function tick() {
		const now = new Date();
		utcEl.textContent = `${pad(now.getUTCHours())}:${pad(now.getUTCMinutes())}:${pad(now.getUTCSeconds())}`;
		localEl.textContent = `${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}`;
	}
	tick();
	setInterval(tick, 1000);

	// --- Theme -------------------------------------------------------------------------

	const themeButtons = [...document.querySelectorAll('[data-theme-choice]')];

	function renderTheme() {
		themeButtons.forEach((button) => {
			button.setAttribute('aria-checked', String(button.dataset.themeChoice === Theme.get()));
		});
	}
	themeButtons.forEach((button) => button.addEventListener('click', () => Theme.set(button.dataset.themeChoice)));
	Theme.onChange(renderTheme);
	renderTheme();

	// --- Simulation --------------------------------------------------------------------

	function setSimulation(enabled) {
		document.querySelector('.sim-tag').hidden = !enabled;
		document.querySelector('.rail-test').hidden = !enabled;
	}

	// --- Role --------------------------------------------------------------------------

	/** The users drawer is for administrators; the test page stays visible and says which role it needs. */
	window.OtonomAuth.onUser(() => {
		document.querySelector('.rail-users').hidden = window.OtonomAuth.need('YONETICI') !== null;
		const testEl = document.querySelector('.rail-test');
		const reason = window.OtonomAuth.need('OPERATOR');
		if (reason === null) {
			testEl.removeAttribute('aria-disabled');
			testEl.href = 'test.html';
			testEl.title = 'Simülasyon arızalarını tetikleme sayfası';
		} else {
			testEl.removeAttribute('href');
			testEl.setAttribute('aria-disabled', 'true');
			testEl.title = reason;
		}
	});

	// --- Keys --------------------------------------------------------------------------

	/** True while the operator types into a field; then the shortcuts stay off. */
	function isTyping(event) {
		const target = event.target;
		return target instanceof HTMLElement
			&& (target.isContentEditable || ['INPUT', 'SELECT', 'TEXTAREA'].includes(target.tagName));
	}

	/** Drawer keys (DESIGN.md 7): F fleet, G missions, B zones, O operations, A alarms. */
	const DRAWER_KEYS = { f: 'fleet', g: 'missions', b: 'zones', o: 'operations', a: 'alarms' };

	// Registered before the other modules' Esc handlers, so a mode is still active when this runs.
	document.addEventListener('keydown', (event) => {
		if (event.key === 'Escape') {
			if (!escapeGuard() && current !== null) {
				close();
			}
			return;
		}
		if (isTyping(event) || event.ctrlKey || event.metaKey || event.altKey) {
			return;
		}
		const drawer = DRAWER_KEYS[event.key.toLocaleLowerCase('en')];
		if (drawer) {
			event.preventDefault();
			toggle(drawer);
		}
	});

	return {
		open,
		close,
		toggle,
		current: () => current,
		/** listener(name or null) after the drawer opens, changes or closes. */
		onChange: (listener) => listeners.push(listener),
		coveredLeftPx,
		/** guard(): true while a map mode owns Esc, so Esc does not also close the drawer. */
		setEscapeGuard: (guard) => {
			escapeGuard = guard;
		},
		setSimulation,
		isTyping,
	};
})();
