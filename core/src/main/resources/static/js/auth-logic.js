'use strict';

/*
 * The decisions about roles, without the page: what the user's role allows (the core's table is
 * security/AccessRules.java and has the last word), why a change of a user is not possible, and where the login page
 * goes afterwards. Tested by AuthLogicJsTest.
 */
globalThis.OtonomAuthLogic = (() => {
	/** Each role includes the ones before it. */
	const ROLES = ['IZLEYICI', 'OPERATOR', 'ONAYLAYICI', 'YONETICI'];
	const ROLE_LABELS = { IZLEYICI: 'İZLEYİCİ', OPERATOR: 'OPERATÖR', ONAYLAYICI: 'ONAYLAYICI', YONETICI: 'YÖNETİCİ' };
	const ROLE_NOTES = {
		IZLEYICI: 'Yalnız görüntüler; tekrar ve raporları açar',
		OPERATOR: 'İHA komutları, görevler, operasyonlar, alarm onayı',
		ONAYLAYICI: 'Operatör yetkileri + operasyon onayı ve reddi',
		YONETICI: 'Tüm yetkiler + bölgeler ve kullanıcılar',
	};
	/** The role each step of an operation needs; EDIT also stands for creating and deleting one. */
	const ACTION_ROLES = { APPROVE: 'ONAYLAYICI', REJECT: 'ONAYLAYICI' };
	const LOADING = 'Kullanıcı bilgisi alınıyor';
	const OWN_SUBMISSION = 'Kendi onaya gönderdiğiniz operasyonu onaylayamazsınız';

	/** @param user { username, role } or null while it is not known yet; @return why not, or null */
	function need(user, role) {
		if (!user) {
			return LOADING;
		}
		return ROLES.indexOf(user.role) >= ROLES.indexOf(role) ? null : `Bu işlem için ${ROLE_LABELS[role]} rolü gerekir`;
	}

	/** Why the user cannot take this step of the operation, or null; the operation's own state is not looked at. */
	function operationBlock(user, action, operation) {
		const role = need(user, ACTION_ROLES[action] ?? 'OPERATOR');
		if (role !== null) {
			return role;
		}
		return action === 'APPROVE' && operation?.approval?.submittedBy === user.username ? OWN_SUBMISSION : null;
	}

	const isLastAdmin = (user, users) => user.role === 'YONETICI' && user.enabled
		&& !users.some((other) => other.id !== user.id && other.role === 'YONETICI' && other.enabled);

	/** Why the role of `user` cannot change, or null. */
	function roleBlock(user, users, me) {
		if (user.role === 'YONETICI' && user.username === me?.username) {
			return 'Kendi yönetici rolünüzü kaldıramazsınız';
		}
		return isLastAdmin(user, users) ? 'Son etkin yöneticinin rolü değiştirilemez' : null;
	}

	/** Why `user` cannot be disabled, or null. */
	function disableBlock(user, users) {
		return isLastAdmin(user, users) ? 'Son etkin yönetici pasifleştirilemez' : null;
	}

	/** Why a new user cannot be saved, or null; the core checks the same (UserRules). */
	function usernameBlock(username) {
		return /^[a-z0-9._-]{3,50}$/.test(username.trim().toLowerCase()) ? null
			: 'Kullanıcı adı: 3-50 karakter; a-z, 0-9, nokta, alt çizgi, tire';
	}

	function passwordBlock(password) {
		return password.trim() === '' || password.length < 8 ? 'Parola en az 8 karakter olmalı' : null;
	}

	/** Whether the account is locked at `now` (ms). */
	const isLocked = (user, now) => user.lockedUntil != null && Date.parse(user.lockedUntil) > now;

	/** The page after the login: a path of this site, else the map (?next= can be written by anybody). */
	function nextPage(next) {
		return typeof next === 'string' && /^\/(?![/\\])[^\\\u0000-\u001f]*$/.test(next) && !next.startsWith('/login') ? next : '/';
	}

	return {
		ROLES,
		ROLE_LABELS,
		ROLE_NOTES,
		OWN_SUBMISSION,
		need,
		operationBlock,
		roleBlock,
		disableBlock,
		usernameBlock,
		passwordBlock,
		isLocked,
		nextPage,
	};
})();
