'use strict';

/*
 * Color theme shared by the map (index.html) and the test page (test.html): dark by
 * default, light on request. The choice is kept in localStorage and set as
 * data-theme on <html>, which map.css reads. Loaded in <head>, so the page never
 * flashes in the other theme. Exposed as window.OtonomTheme.
 */
window.OtonomTheme = (() => {
	const KEY = 'otonom.theme';
	const THEMES = ['dark', 'light'];
	const listeners = [];

	function read() {
		try {
			const value = localStorage.getItem(KEY);
			return THEMES.includes(value) ? value : 'dark';
		} catch {
			// Storage may be unavailable (private mode, blocked site data).
			return 'dark';
		}
	}

	let current = read();
	document.documentElement.dataset.theme = current;

	function set(theme) {
		if (!THEMES.includes(theme) || theme === current) {
			return;
		}
		current = theme;
		document.documentElement.dataset.theme = theme;
		try {
			localStorage.setItem(KEY, theme);
		} catch {
			// See read().
		}
		listeners.forEach((listener) => listener(theme));
	}

	return {
		get: () => current,
		set,
		/** listener(theme) after every change. */
		onChange: (listener) => listeners.push(listener),
	};
})();
