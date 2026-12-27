'use strict';

/*
 * The "Kullanıcılar" drawer (YÖNETİCİ only): the users with role and last login, adding one, and for the chosen one
 * the role, disabling and a new password. Every change asks first, since it ends the user's open sessions. The list is
 * read when the drawer opens and after each change; it does not follow other administrators live.
 */
(() => {
	const Auth = window.OtonomAuth;
	const Logic = window.OtonomAuthLogic;
	const Ui = window.OtonomUi;
	const Layout = window.OtonomLayout;
	const paneEl = document.querySelector('.user-body');
	const BUSY = 'İşlem sürüyor';

	let users = [];
	let selectedId = null;
	/** The open question: { text, yes, needsPassword, run(password) }, or null. */
	let question = null;
	let busy = false;
	let loadError = null;

	const roleOptions = Logic.ROLES.map((role) => `<option value="${role}">${Logic.ROLE_LABELS[role]}</option>`).join('');
	paneEl.innerHTML = `
		<button type="button" class="user-new">YENİ KULLANICI</button>
		<form class="user-form" novalidate hidden>
			<h3 class="user-form-title">Yeni kullanıcı</h3>
			<label class="operation-field"><span class="label">KULLANICI ADI</span>
				<input type="text" class="user-form-name" maxlength="50" autocomplete="off" autocapitalize="none" spellcheck="false"></label>
			<label class="operation-field"><span class="label">PAROLA</span>
				<input type="password" class="user-form-password" autocomplete="new-password"></label>
			<label class="operation-field"><span class="label">ROL</span>
				<select class="user-form-role">${roleOptions}</select></label>
			<div class="user-role-note"></div>
			<div class="mission-reason user-form-reason" hidden></div>
			<div class="operation-form-actions">
				<button type="submit" class="user-form-save primary">EKLE</button>
				<button type="button" class="user-form-cancel ghost">VAZGEÇ</button>
			</div>
		</form>
		<div class="mission-error user-error" role="alert" hidden></div>
		<ul class="user-list"></ul>
		<div class="user-detail" hidden>
			<h3 class="user-detail-name"></h3>
			<div class="user-login-time"></div>
			<label class="operation-field"><span class="label">ROL</span>
				<select class="user-role-select">${roleOptions}</select></label>
			<div class="user-role-note"></div>
			<div class="user-actions">
				<button type="button" class="user-toggle"></button>
				<button type="button" class="user-reset">PAROLA SIFIRLA</button>
			</div>
			<div class="mission-reason user-reason" hidden></div>
			<form class="user-confirm" novalidate hidden>
				<div class="text"></div>
				<label class="operation-field user-new-password"><span class="label">YENİ PAROLA</span>
					<input type="password" autocomplete="new-password"></label>
				<div class="mission-reason user-confirm-reason" hidden></div>
				<div class="confirm-actions">
					<button type="submit" class="confirm-yes primary"></button>
					<button type="button" class="confirm-no ghost">VAZGEÇ</button>
				</div>
			</form>
		</div>`;
	const $ = (selector) => paneEl.querySelector(selector);
	const newEl = $('.user-new');
	const formEl = $('.user-form');
	const nameEl = $('.user-form-name');
	const passwordEl = $('.user-form-password');
	const formRoleEl = $('.user-form-role');
	const saveEl = $('.user-form-save');
	const cancelEl = $('.user-form-cancel');
	const errorEl = $('.user-error');
	const listEl = $('.user-list');
	const detailEl = $('.user-detail');
	const roleEl = $('.user-role-select');
	const toggleEl = $('.user-toggle');
	const resetEl = $('.user-reset');
	const confirmEl = $('.user-confirm');
	const newPasswordEl = $('.user-new-password input');
	const yesEl = confirmEl.querySelector('.confirm-yes');
	const noEl = confirmEl.querySelector('.confirm-no');

	/** Rejects with the ProblemDetail's detail as the message. */
	async function request(url, method = 'GET', body = undefined) {
		let response;
		try {
			response = await Auth.fetch(url, {
				method,
				headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
				body: body === undefined ? undefined : JSON.stringify(body),
			});
		} catch {
			throw new Error('Sunucuya ulaşılamadı');
		}
		const answer = await response.json().catch(() => null);
		if (!response.ok) {
			throw new Error(answer?.detail ?? `HTTP ${response.status}`);
		}
		return answer;
	}

	async function load() {
		try {
			users = await request('/api/users');
			loadError = null;
		} catch (error) {
			loadError = `Kullanıcılar alınamadı: ${error.message}`;
		}
		render();
	}

	/** One change at a time; the list is read again after it. */
	async function run(action) {
		busy = true;
		showError(null);
		render();
		let done = false;
		try {
			await action();
			done = true;
		} catch (error) {
			showError(error.message);
		}
		busy = false;
		await load();
		return done;
	}

	function showError(text) {
		errorEl.textContent = text ?? '';
		errorEl.hidden = !text;
	}

	function setBlocked(control, reason) {
		control.disabled = reason !== null;
		control.title = reason ?? '';
	}

	function setReason(el, reason) {
		el.textContent = reason ?? '';
		el.hidden = !reason;
	}

	const dateText = (iso) => new Date(iso).toLocaleString('tr-TR', { day: '2-digit', month: '2-digit', year: 'numeric',
		hour: '2-digit', minute: '2-digit' });

	function pill(text, className) {
		const el = document.createElement('span');
		el.className = `pill ${className}`.trim();
		el.textContent = text;
		return el;
	}

	function row(user) {
		const item = document.createElement('li');
		const button = document.createElement('button');
		button.type = 'button';
		button.className = 'user-row';
		button.classList.toggle('selected', user.id === selectedId);
		button.classList.toggle('is-disabled', !user.enabled);
		button.setAttribute('aria-pressed', String(user.id === selectedId));
		setBlocked(button, busy ? BUSY : null);
		const name = document.createElement('span');
		name.className = 'name';
		name.textContent = user.username + (user.username === Auth.user()?.username ? ' (siz)' : '');
		name.title = user.username;
		const badges = document.createElement('span');
		badges.className = 'badges';
		if (!user.enabled) {
			badges.append(pill('PASİF', ''));
		} else if (Logic.isLocked(user, Date.now())) {
			badges.append(pill('KİLİTLİ', 'warn'));
		}
		badges.append(pill(Logic.ROLE_LABELS[user.role] ?? user.role, ''));
		button.append(name, badges);
		button.addEventListener('click', () => {
			selectedId = selectedId === user.id ? null : user.id;
			closeQuestion();
			formEl.hidden = true;
			showError(null);
			render();
		});
		item.append(button);
		return item;
	}

	function render() {
		const user = users.find((u) => u.id === selectedId) ?? null;
		newEl.hidden = !formEl.hidden;
		setBlocked(newEl, busy ? BUSY : null);
		// One filled button (DESIGN.md 1.8): the form's, the question's, else this one.
		newEl.classList.toggle('primary', question === null);
		if (loadError) {
			showError(loadError);
		}
		if (users.length === 0) {
			const empty = document.createElement('li');
			empty.className = 'empty';
			empty.textContent = loadError ? 'Liste yok' : 'Yükleniyor…';
			listEl.replaceChildren(empty);
		} else {
			listEl.replaceChildren(...users.map(row));
		}
		renderForm();
		detailEl.hidden = user === null;
		if (user) {
			renderDetail(user);
		}
	}

	function renderForm() {
		const reason = Logic.usernameBlock(nameEl.value) ?? Logic.passwordBlock(passwordEl.value);
		formEl.querySelector('.user-role-note').textContent = Logic.ROLE_NOTES[formRoleEl.value];
		setBlocked(saveEl, busy ? BUSY : reason);
		setReason($('.user-form-reason'), busy ? null : reason);
		[cancelEl, nameEl, passwordEl, formRoleEl].forEach((control) => setBlocked(control, busy ? BUSY : null));
	}

	function renderDetail(user) {
		const waiting = busy ? BUSY : (question ? 'Önce açık onayı yanıtlayın' : null);
		const roleReason = Logic.roleBlock(user, users, Auth.user());
		const disableReason = user.enabled ? Logic.disableBlock(user, users) : null;
		$('.user-detail-name').textContent = user.username;
		$('.user-login-time').textContent = (user.lastLoginAt ? `Son giriş: ${dateText(user.lastLoginAt)}` : 'Hiç giriş yapmadı')
			+ (Logic.isLocked(user, Date.now()) ? ` · ${dateText(user.lockedUntil)} saatine kadar kilitli` : '');
		if (!question) {
			roleEl.value = user.role;
		}
		detailEl.querySelector('.user-role-note').textContent = Logic.ROLE_NOTES[roleEl.value];
		setBlocked(roleEl, waiting ?? roleReason);
		toggleEl.textContent = user.enabled ? 'PASİFLEŞTİR' : 'ETKİNLEŞTİR';
		setBlocked(toggleEl, waiting ?? disableReason);
		setBlocked(resetEl, waiting);
		setReason($('.user-reason'), waiting ? null : [...new Set([roleReason, disableReason].filter(Boolean))].join(' · '));

		confirmEl.hidden = question === null;
		if (question) {
			confirmEl.querySelector('.text').textContent = question.text;
			$('.user-new-password').hidden = !question.needsPassword;
			yesEl.textContent = Ui.upper(question.yes);
			const reason = question.needsPassword ? Logic.passwordBlock(newPasswordEl.value) : null;
			setBlocked(yesEl, busy ? BUSY : reason);
			setReason($('.user-confirm-reason'), busy ? null : reason);
			setBlocked(noEl, busy ? BUSY : null);
			setBlocked(newPasswordEl, busy ? BUSY : null);
		}
	}

	function ask(asked) {
		question = asked;
		newPasswordEl.value = '';
		showError(null);
		render();
		(asked.needsPassword ? newPasswordEl : yesEl).focus();
		confirmEl.scrollIntoView({ block: 'nearest' });
	}

	function closeQuestion() {
		question = null;
		newPasswordEl.value = '';
	}

	function closeForm() {
		formEl.hidden = true;
		formEl.reset();
	}

	const selected = () => users.find((u) => u.id === selectedId);

	roleEl.addEventListener('change', () => {
		const user = selected();
		const role = roleEl.value;
		if (role !== user.role) {
			ask({
				text: `${user.username} kullanıcısının rolü ${Logic.ROLE_LABELS[user.role]} yerine ${Logic.ROLE_LABELS[role]} `
					+ 'olacak. Açık oturumları kapanır.',
				yes: 'Rolü değiştir',
				run: () => request(`/api/users/${user.id}/role`, 'PUT', { role }),
			});
		}
	});
	toggleEl.addEventListener('click', () => {
		const user = selected();
		ask({
			text: user.enabled ? `${user.username} pasifleştirilecek: giriş yapamaz ve açık oturumları hemen kapanır.`
				: `${user.username} etkinleştirilecek ve yeniden giriş yapabilecek.`,
			yes: user.enabled ? 'Pasifleştir' : 'Etkinleştir',
			run: () => request(`/api/users/${user.id}/enabled`, 'PUT', { enabled: !user.enabled }),
		});
	});
	resetEl.addEventListener('click', () => {
		const user = selected();
		const own = user.username === Auth.user()?.username;
		ask({
			text: own ? 'Kendi parolanız değişecek; sizin oturumunuz da kapanır, yeni parolayla girersiniz.'
				: `${user.username} için yeni parola. Açık oturumları kapanır, varsa giriş kilidi açılır.`,
			yes: 'Parolayı sıfırla',
			needsPassword: true,
			run: (password) => request(`/api/users/${user.id}/password`, 'PUT', { password }),
		});
	});
	newPasswordEl.addEventListener('input', () => renderDetail(selected()));
	noEl.addEventListener('click', () => {
		closeQuestion();
		render();
	});
	confirmEl.addEventListener('submit', async (event) => {
		event.preventDefault();
		if (busy || yesEl.disabled || !question) {
			return;
		}
		const asked = question;
		const password = newPasswordEl.value;
		await run(() => asked.run(password));
		closeQuestion();
		render();
	});

	newEl.addEventListener('click', () => {
		selectedId = null;
		closeQuestion();
		showError(null);
		formEl.hidden = false;
		render();
		nameEl.focus();
	});
	cancelEl.addEventListener('click', () => {
		closeForm();
		showError(null);
		render();
	});
	[nameEl, passwordEl, formRoleEl].forEach((control) => control.addEventListener('input', renderForm));
	formEl.addEventListener('submit', async (event) => {
		event.preventDefault();
		if (busy || saveEl.disabled) {
			return;
		}
		const body = { username: nameEl.value, password: passwordEl.value, role: formRoleEl.value };
		if (await run(() => request('/api/users', 'POST', body))) {
			closeForm();
			render();
		}
	});

	Layout.onChange((name) => {
		if (name === 'users') {
			load();
		} else {
			// No typed password stays behind a closed drawer.
			closeForm();
			closeQuestion();
		}
	});
	render();
})();
