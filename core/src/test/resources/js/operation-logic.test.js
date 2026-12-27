'use strict';

/*
 * Tests of static/js/operation-logic.js, run by OperationLogicJsTest (GraalJS). Each entry of `tests`
 * is one test; a thrown Error fails it.
 */
const Logic = globalThis.OtonomOperationLogic;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

const START = '2026-12-21T09:00:00Z';

function operation(status, overrides) {
	return { id: 1, name: 'Şafak', status, startedAt: status === 'PLANNED' ? null : START, endedAt: null,
		drones: [{ droneId: 1, missionId: 5 }, { droneId: 2, missionId: 6 }, { droneId: 3, missionId: null }],
		...overrides };
}

const label = (type) => ({ RTL: 'Eve dön', LOITER: 'Bekle', TAKEOFF: 'Kalkış' })[type];

function result(overrides) {
	return { droneId: 2, outcome: 'SENT', command: 'LOITER', commandId: null, launchCancelled: false, reason: null,
		...overrides };
}

const tests = {

	// --- allowed actions (OperationRules) ------------------------------------------------------

	'each status allows exactly the actions of the core'() {
		const allowed = {
			PLANNED: ['START', 'EDIT'],
			ACTIVE: ['PAUSE', 'COMPLETE', 'ABORT'],
			PAUSED: ['RESUME', 'COMPLETE', 'ABORT'],
			COMPLETED: [],
			ABORTED: [],
		};
		const actions = [...Object.keys(Logic.ACTIONS), 'EDIT'];
		assertEqual(actions, ['START', 'PAUSE', 'RESUME', 'COMPLETE', 'ABORT', 'EDIT'], 'actions');
		Object.entries(allowed).forEach(([status, expected]) => {
			assertEqual(actions.filter((a) => Logic.blockReason(a, operation(status)) === null), expected, status);
		});
	},

	'an operation can be replayed once it was started, whatever became of it'() {
		assertEqual(['ACTIVE', 'PAUSED', 'COMPLETED', 'ABORTED'].map((s) => Logic.replayBlockReason(operation(s))),
			[null, null, null, null], 'started');
		assertEqual(Logic.replayBlockReason(operation('PLANNED')), 'Operasyon henüz başlatılmadı, kayıtlı uçuş yok', 'planned');
		assertEqual(Logic.replayBlockReason(operation('ABORTED', { startedAt: null })),
			'Operasyon hiç başlatılmadı, kayıtlı uçuş yok', 'aborted before the start');
	},

	'only what is active, paused or aborted stands out, and only a step forward is the main button'() {
		const statuses = Object.keys(Logic.STATUS_LABELS);
		assertEqual(statuses.map((s) => Logic.STATUS_BADGES[s] ?? 'neutral'),
			['neutral', 'accent', 'warn', 'neutral', 'crit'], 'badges');
		assertEqual(statuses.map((s) => Logic.PRIMARY_ACTIONS[s] ?? null), ['START', null, 'RESUME', null, null], 'primary');
		Object.entries(Logic.PRIMARY_ACTIONS).forEach(([status, action]) => {
			assertEqual(Logic.blockReason(action, operation(status)), null, `${action} in ${status}`);
		});
	},

	'a refused action says why'() {
		assertEqual(Logic.blockReason('PAUSE', operation('PLANNED')), 'Operasyon henüz başlatılmadı', 'planned');
		assertEqual(Logic.blockReason('START', operation('PAUSED')), 'Operasyon zaten başlatıldı', 'started');
		assertEqual(Logic.blockReason('PAUSE', operation('PAUSED')), 'Operasyon zaten duraklatıldı', 'paused');
		assertEqual(Logic.blockReason('RESUME', operation('ACTIVE')), 'Operasyon duraklatılmadı, zaten sürüyor', 'active');
		assertEqual(Logic.blockReason('EDIT', operation('ACTIVE')), 'Yalnızca planlanan operasyon düzenlenebilir', 'edit');
		assertEqual(Logic.blockReason('ABORT', operation('COMPLETED')), 'Operasyon tamamlandı, artık değişmez', 'completed');
		assertEqual(Logic.blockReason('START', operation('ABORTED')), 'Operasyon iptal edildi, artık değişmez', 'aborted');
	},

	'a drone in another running operation blocks the start'() {
		const other = operation('PAUSED', { id: 2, name: 'Alaca', drones: [{ droneId: 2, missionId: null }] });
		const planned = operation('PLANNED');
		assertEqual(Logic.blockReason('START', planned, [planned, other]), 'IHA-2 şu anda "Alaca" operasyonunda', 'busy');
		assertEqual(Logic.blockReason('START', planned, [planned, { ...other, status: 'COMPLETED' }]), null, 'ended');
		assertEqual(Logic.blockReason('START', planned, [planned, { ...other, status: 'PLANNED' }]), null, 'planned');
	},

	// --- confirmation --------------------------------------------------------------------------

	'the question names the action, the operation and its size'() {
		const starts = { START: 'Şafak başlatılacak: 3 İHA, 2 görev.', PAUSE: 'Şafak duraklatılacak: 3 İHA, 2 görev.',
			RESUME: 'Şafak devam ettirilecek: 3 İHA, 2 görev.', COMPLETE: 'Şafak tamamlanacak: 3 İHA, 2 görev.',
			ABORT: 'Şafak iptal edilecek: 3 İHA, 2 görev.' };
		Object.entries(starts).forEach(([action, text]) => {
			assertEqual(Logic.confirmText(action, operation('ACTIVE')).startsWith(text), true, action);
		});
	},

	'the start question tells about spares only when there are some'() {
		assertEqual(Logic.confirmText('START', operation('PLANNED')).includes("Görevsiz 1 İHA'ya komut gitmez"), true, 'spare');
		const all = operation('PLANNED', { drones: [{ droneId: 1, missionId: 5 }] });
		assertEqual(Logic.confirmText('START', all).includes('Görevsiz'), false, 'no spare');
		assertEqual(Logic.confirmText('START', operation('PLANNED', { drones: [] })), 'Şafak başlatılacak: 0 İHA, 0 görev.', 'empty');
	},

	// --- T+ --------------------------------------------------------------------------------------

	'the running time is T+hh:mm:ss'() {
		assertEqual(Logic.formatElapsed(872999), 'T+00:14:32', 'minutes');
		assertEqual(Logic.formatElapsed(0), 'T+00:00:00', 'zero');
		assertEqual(Logic.formatElapsed(-5000), 'T+00:00:00', 'the browser clock is behind');
		assertEqual(Logic.formatElapsed((100 * 3600 + 61) * 1000), 'T+100:01:01', 'over 99 hours');
	},

	'the running time stops at the end and is unknown before the start'() {
		const now = Date.parse('2026-12-21T12:00:00Z');
		assertEqual(Logic.elapsedText(operation('ACTIVE'), now), 'T+03:00:00', 'active');
		assertEqual(Logic.elapsedText(operation('PAUSED'), now), 'T+03:00:00', 'paused');
		assertEqual(Logic.elapsedText(operation('COMPLETED', { endedAt: '2026-12-21T09:30:05Z' }), now), 'T+00:30:05', 'ended');
		assertEqual(Logic.elapsedText(operation('PLANNED'), now), null, 'planned');
	},

	// --- results ------------------------------------------------------------------------------------

	'each outcome reads as a sentence with its full reason'() {
		const reason = 'Kalkış başarısız: ' + 'uzun sebep '.repeat(30).trim();
		assertEqual(Logic.resultLines([result({})], label)[0], 'IHA-2: Bekle gönderildi', 'sent');
		assertEqual(Logic.resultLines([result({ outcome: 'REJECTED', reason })], label)[0], `IHA-2: Bekle reddedildi: ${reason}`, 'rejected');
		assertEqual(Logic.resultLines([result({ outcome: 'REJECTED', command: null, reason: 'Sebep' })], label)[0],
			'IHA-2: Komut reddedildi: Sebep', 'no command');
		assertEqual(Logic.resultLines([result({ outcome: 'SKIPPED', command: null, reason: 'İHA yerde' })], label)[0],
			'IHA-2 atlandı: İHA yerde', 'skipped');
		assertEqual(Logic.resultLines([result({ outcome: 'DEFERRED', command: 'RTL', reason: 'Yükleme sürüyor' })], label)[0],
			'IHA-2: Eve dön ertelendi: Yükleme sürüyor', 'deferred');
		assertEqual(Logic.resultLines([result({ launchCancelled: true })], label)[0],
			'IHA-2: Bekle gönderildi (süren görev başlatması iptal edildi)', 'launch cancelled');
	},

	'drones with the same result share a line, in order'() {
		const results = [result({ droneId: 1 }), result({ droneId: 2, outcome: 'REJECTED', reason: 'Sebep A' }),
			result({ droneId: 3 }), result({ droneId: 4, outcome: 'REJECTED', reason: 'Sebep B' })];
		assertEqual(Logic.resultLines(results, label), ['IHA-1, IHA-3: Bekle gönderildi', 'IHA-2: Bekle reddedildi: Sebep A',
			'IHA-4: Bekle reddedildi: Sebep B'], 'lines');
		assertEqual(Logic.resultLines([], label), [], 'no drones');
	},

	'only a rejection needs attention'() {
		assertEqual(Logic.hasRejection([result({}), result({ outcome: 'SKIPPED' }), result({ outcome: 'DEFERRED' })]), false, 'none');
		assertEqual(Logic.hasRejection([result({}), result({ outcome: 'REJECTED' })]), true, 'one');
	},

	// --- lists ----------------------------------------------------------------------------------------

	'running operations come first, then planned, then ended, the newest first'() {
		const list = [operation('COMPLETED', { id: 1 }), operation('PLANNED', { id: 2 }), operation('ACTIVE', { id: 3 }),
			operation('ABORTED', { id: 4 }), operation('PAUSED', { id: 5 }), operation('PLANNED', { id: 6 })];
		assertEqual(Logic.sorted(list).map((o) => o.id), [5, 3, 6, 2, 4, 1], 'order');
	},

	'the top bar takes the ACTIVE operation started last, then the PAUSED ones'() {
		const list = [operation('ACTIVE', { id: 1 }), operation('ACTIVE', { id: 2, startedAt: '2026-12-21T10:00:00Z' }),
			operation('PAUSED', { id: 3, startedAt: '2026-12-21T11:00:00Z' }), operation('PLANNED', { id: 4 }),
			operation('COMPLETED', { id: 5 }), operation('ABORTED', { id: 6 })];
		assertEqual(Logic.topbarOperations(list).map((o) => o.id), [2, 1, 3], 'running');
	},

	'the top bar keeps a paused operation when it is the only running one'() {
		const list = [operation('PAUSED', { id: 1 }), operation('COMPLETED', { id: 2 })];
		assertEqual(Logic.topbarOperations(list).map((o) => o.id), [1], 'paused');
		assertEqual(Logic.topbarOperations([operation('PLANNED', { id: 3 })]), [], 'none running');
	},

	'a drone belongs to the running operation only'() {
		const list = [operation('PLANNED', { id: 1 }), operation('COMPLETED', { id: 2 }), operation('PAUSED', { id: 3 })];
		assertEqual(Logic.runningOperationOf(2, list)?.id, 3, 'paused');
		assertEqual(Logic.runningOperationOf(9, list), null, 'in none');
	},

	'events are merged once each, newest first, up to the limit'() {
		const event = (id, at) => ({ id, at });
		const known = [event(3, '2026-12-21T09:00:02.5Z'), event(1, '2026-12-21T09:00:00Z')];
		const added = [event(4, '2026-12-21T09:00:02.5Z'), event(3, '2026-12-21T09:00:02.5Z'), event(2, '2026-12-21T09:00:01Z')];
		assertEqual(Logic.mergeEvents(known, added, 10).map((e) => e.id), [4, 3, 2, 1], 'merged');
		assertEqual(Logic.mergeEvents(known, added, 2).map((e) => e.id), [4, 3], 'limited');
	},

	// --- form ---------------------------------------------------------------------------------------------

	'only the changed drones are sent, a changed mission as removal and addition'() {
		const stored = [{ droneId: 1, missionId: 5 }, { droneId: 2, missionId: null }, { droneId: 3, missionId: 6 }];
		const wanted = [{ droneId: 1, missionId: 5 }, { droneId: 3, missionId: 7 }, { droneId: 4, missionId: null }];
		assertEqual(Logic.memberChanges(stored, wanted),
			{ remove: [2, 3], add: [{ droneId: 3, missionId: 7 }, { droneId: 4, missionId: null }] }, 'changes');
		assertEqual(Logic.memberChanges(stored, stored), { remove: [], add: [] }, 'unchanged');
	},

};
