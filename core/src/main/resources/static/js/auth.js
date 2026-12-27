'use strict';

/*
 * The logged in user on every page but the login: name, role and ÇIKIŞ in the top bar, the requests to the core
 * (CSRF header, back to the login page when the session is over) and what the role allows. Exposed as
 * window.OtonomAuth; the decisions are in auth-logic.js.
 */
window.OtonomAuth = (() => {
	const Logic = window.OtonomAuthLogic;
	const CSRF_COOKIE = 'XSRF-TOKEN';
	const CSRF_HEADER = 'X-XSRF-TOKEN';
	const listeners = [];
	let user = null;
	let leaving = false;

	/** The CSRF header of the moment; also for the STOMP CONNECT. */
	function csrfHeaders() {
		const cookie = document.cookie.split('; ').find((c) => c.startsWith(`${CSRF_COOKIE}=`));
		return cookie ? { [CSRF_HEADER]: decodeURIComponent(cookie.slice(CSRF_COOKIE.length + 1)) } : {};
	}

	function toLogin() {
		if (!leaving) {
			leaving = true;
			location.assign(`/login.html?next=${encodeURIComponent(location.pathname + location.search)}`);
		}
	}

	/** fetch() for the core's API. A 401 still resolves, while the page is already on its way to the login. */
	async function request(url, options = {}) {
		const headers = { ...options.headers };
		if (!['GET', 'HEAD'].includes(options.method ?? 'GET')) {
			Object.assign(headers, csrfHeaders());
		}
		const response = await fetch(url, { ...options, headers });
		if (response.status === 401) {
			toLogin();
		}
		return response;
	}

	/** Asks the core who is logged in. After a lost WebSocket it tells an ended session from a core that is away. */
	async function check() {
		try {
			const response = await request('/api/auth/me');
			if (response.ok) {
				user = await response.json();
				render();
				listeners.forEach((listener) => listener(user));
			}
		} catch {
			// The core is away; the page's own connection state says so.
		}
	}

	async function logout() {
		logoutEl.disabled = true;
		logoutEl.title = 'Çıkış yapılıyor';
		try {
			const response = await request('/logout', { method: 'POST' });
			if (!response.ok) {
				throw new Error(`HTTP ${response.status}`);
			}
			leaving = true;
			location.assign('/login.html');
		} catch (error) {
			console.error('Çıkış yapılamadı:', error);
			logoutEl.disabled = false;
			logoutEl.title = 'Çıkış yapılamadı; yeniden deneyin';
		}
	}

	const boxEl = document.querySelector('.user-box');
	const nameEl = boxEl?.querySelector('.user-name');
	const roleEl = boxEl?.querySelector('.user-role');
	const logoutEl = boxEl?.querySelector('.user-logout');
	logoutEl?.addEventListener('click', logout);

	function render() {
		if (boxEl) {
			nameEl.textContent = user.username;
			nameEl.title = user.username;
			roleEl.textContent = Logic.ROLE_LABELS[user.role] ?? user.role;
			roleEl.title = Logic.ROLE_NOTES[user.role] ?? '';
			boxEl.hidden = false;
		}
	}

	check();

	return {
		fetch: request,
		csrfHeaders,
		check,
		/** { username, role }, or null until the core answered. */
		user: () => user,
		/** Why the user's role does not allow what needs `role`, or null. */
		need: (role) => Logic.need(user, role),
		/** listener(user) every time the core told who is logged in. */
		onUser: (listener) => {
			listeners.push(listener);
			if (user) {
				listener(user);
			}
		},
	};
})();
