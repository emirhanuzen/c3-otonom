'use strict';

/* The login page (login.html): sends the form to POST /login and goes on to the page that was asked for. */
(() => {
	const Logic = window.OtonomAuthLogic;
	const form = document.querySelector('.login-form');
	const usernameEl = form.elements.username;
	const passwordEl = form.elements.password;
	const submitEl = form.querySelector('button');
	const errorEl = form.querySelector('.login-error');

	function csrfToken() {
		const cookie = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='));
		return cookie ? decodeURIComponent(cookie.slice('XSRF-TOKEN='.length)) : '';
	}

	function showError(text) {
		errorEl.textContent = text ?? '';
		errorEl.hidden = !text;
	}

	function setBusy(busy) {
		submitEl.disabled = busy;
		submitEl.title = busy ? 'Giriş yapılıyor' : '';
		submitEl.textContent = busy ? 'GİRİLİYOR…' : 'GİRİŞ';
	}

	async function logIn() {
		const response = await fetch('/login', {
			method: 'POST',
			headers: { 'X-XSRF-TOKEN': csrfToken() },
			body: new URLSearchParams({ username: usernameEl.value, password: passwordEl.value }),
		});
		if (response.ok) {
			location.replace(Logic.nextPage(new URLSearchParams(location.search).get('next')));
			return;
		}
		const problem = await response.json().catch(() => null);
		throw new Error(problem?.detail ?? `Giriş yapılamadı (HTTP ${response.status})`);
	}

	form.addEventListener('submit', async (event) => {
		event.preventDefault();
		if (submitEl.disabled) {
			return;
		}
		if (usernameEl.value.trim() === '' || passwordEl.value === '') {
			showError('Kullanıcı adını ve parolayı yazın');
			(usernameEl.value.trim() === '' ? usernameEl : passwordEl).focus();
			return;
		}
		showError(null);
		setBusy(true);
		try {
			await logIn();
		} catch (error) {
			showError(error instanceof TypeError ? 'Sunucuya ulaşılamadı' : error.message);
			setBusy(false);
			passwordEl.value = '';
			passwordEl.focus();
		}
	});

	usernameEl.focus();
})();
