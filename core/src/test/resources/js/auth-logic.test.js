'use strict';

/*
 * Tests of static/js/auth-logic.js (roles, changes of users, the page after the login), run by AuthLogicJsTest
 * (GraalJS). Each entry of `tests` is one test; a thrown Error fails it.
 */
const Logic = globalThis.OtonomAuthLogic;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

const user = (role, username = 'ayse') => ({ username, role });
const row = (id, role, enabled = true) => ({ id, username: `u${id}`, role, enabled });

const tests = {
	'each role includes the ones before it, and the reason names the needed one'() {
		Logic.ROLES.forEach((has, i) => Logic.ROLES.forEach((needed, j) => {
			assertEqual(Logic.need(user(has), needed) === null, i >= j, `${has} for ${needed}`);
		}));
		assertEqual(Logic.need(user('OPERATOR'), 'ONAYLAYICI'), 'Bu işlem için ONAYLAYICI rolü gerekir', 'reason');
		assertEqual(Logic.need(user('IZLEYICI'), 'OPERATOR'), 'Bu işlem için OPERATÖR rolü gerekir', 'Turkish label');
		assertEqual(Logic.need(user('YENI_ROL'), 'IZLEYICI') === null, false, 'an unknown role may nothing');
		assertEqual(Logic.need(null, 'IZLEYICI'), 'Kullanıcı bilgisi alınıyor', 'not known yet');
	},

	'only the approver steps need the approver, and nobody approves their own'() {
		const own = { approval: { submittedBy: 'ayse' } };
		assertEqual(Logic.operationBlock(user('OPERATOR'), 'START', own), null, 'start');
		assertEqual(Logic.operationBlock(user('OPERATOR'), 'APPROVE', own), 'Bu işlem için ONAYLAYICI rolü gerekir', 'role first');
		assertEqual(Logic.operationBlock(user('YONETICI'), 'APPROVE', own), Logic.OWN_SUBMISSION, 'own');
		assertEqual(Logic.operationBlock(user('YONETICI'), 'REJECT', own), null, 'taking it back');
		assertEqual(Logic.operationBlock(user('ONAYLAYICI', 'veli'), 'APPROVE', own), null, 'somebody else');
		assertEqual(Logic.operationBlock(user('IZLEYICI'), 'EDIT', own), 'Bu işlem için OPERATÖR rolü gerekir', 'edit');
	},

	'the own administrator role and the last administrator stay'() {
		const two = [row(1, 'YONETICI'), row(2, 'YONETICI')];
		assertEqual(Logic.roleBlock(two[0], two, user('YONETICI', 'u1')), 'Kendi yönetici rolünüzü kaldıramazsınız', 'own');
		assertEqual(Logic.roleBlock(two[1], two, user('YONETICI', 'u1')), null, 'the other');
		assertEqual(Logic.disableBlock(two[0], two), null, 'two of them');
		const last = [row(1, 'YONETICI'), row(2, 'YONETICI', false), row(3, 'ONAYLAYICI')];
		assertEqual(Logic.disableBlock(last[0], last), 'Son etkin yönetici pasifleştirilemez', 'last');
		assertEqual(Logic.disableBlock(last[2], last), null, 'no administrator');
	},

	'names and passwords'() {
		['ayse', ' Ayse ', 'a.b-c_1'].forEach((name) => assertEqual(Logic.usernameBlock(name), null, name));
		['', 'ab', 'ayşe', 'iki kelime'].forEach((name) => assertEqual(Logic.usernameBlock(name) !== null, true, name));
		assertEqual(Logic.passwordBlock('12345678'), null, '8');
		assertEqual(Logic.passwordBlock('1234567') !== null, true, '7');
		assertEqual(Logic.passwordBlock('         ') !== null, true, 'blank');
	},

	'a lock ends by itself'() {
		const until = '2026-12-27T12:05:00Z';
		assertEqual(Logic.isLocked({ lockedUntil: until }, Date.parse(until) - 1), true, 'before');
		assertEqual(Logic.isLocked({ lockedUntil: until }, Date.parse(until)), false, 'after');
		assertEqual(Logic.isLocked({ lockedUntil: null }, 0), false, 'never');
	},

	'the login goes back only to a page of this site'() {
		assertEqual(Logic.nextPage('/index.html?replay=3'), '/index.html?replay=3', 'own page');
		[null, '', 'https://kotu.example', '//kotu.example', '/\\kotu.example', '/\t/kotu.example', 'javascript:alert(1)',
			'/login.html'].forEach((next) => assertEqual(Logic.nextPage(next), '/', String(next)));
	},
};
