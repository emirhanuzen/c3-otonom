'use strict';

/*
 * The decisions and texts of the operations (operations.js) that need no DOM, so they can be tested on
 * their own (src/test/resources/js/operation-logic.test.js, run by OperationLogicJsTest). Exposed as
 * window.OtonomOperationLogic (globalThis.OtonomOperationLogic outside a browser).
 *
 * An operation is the core's OperationDto, a result its OperationDroneResultDto. Which action is
 * allowed in which status mirrors the core's OperationRules; the core checks it again and answers 409.
 */
(function (root) {
	const STATUS_LABELS = {
		PLANNED: 'Planlandı',
		ACTIVE: 'Aktif',
		PAUSED: 'Duraklatıldı',
		COMPLETED: 'Tamamlandı',
		ABORTED: 'İptal',
	};

	/** Badge kind per status (map.css .pill, DESIGN.md 5); a status without one is neutral. */
	const STATUS_BADGES = { ACTIVE: 'accent', PAUSED: 'warn', ABORTED: 'crit' };

	/** The action the status leads to, the panel's one filled button; none while the operation runs. */
	const PRIMARY_ACTIONS = { PLANNED: 'START', PAUSED: 'RESUME' };

	/** path: of the POST; button and confirm: the labels; done: the toast's status text. */
	const ACTIONS = {
		START: { path: 'start', button: 'Başlat', confirm: 'Başlat', done: 'Başlatıldı' },
		PAUSE: { path: 'pause', button: 'Duraklat', confirm: 'Duraklat', done: 'Duraklatıldı' },
		RESUME: { path: 'resume', button: 'Devam', confirm: 'Devam ettir', done: 'Devam ettirildi' },
		COMPLETE: { path: 'complete', button: 'Tamamla', confirm: 'Tamamla', done: 'Tamamlandı' },
		ABORT: { path: 'abort', button: 'İptal', confirm: 'İptal et', done: 'İptal edildi' },
	};

	const RUNNING = ['ACTIVE', 'PAUSED'];
	const ENDED_REASONS = {
		COMPLETED: 'Operasyon tamamlandı, artık değişmez',
		ABORTED: 'Operasyon iptal edildi, artık değişmez',
	};

	function isRunning(operation) {
		return RUNNING.includes(operation.status);
	}

	function droneName(droneId) {
		return `IHA-${droneId}`;
	}

	/** The ACTIVE or PAUSED operation the drone is in, or null; there is at most one. */
	function runningOperationOf(droneId, operations) {
		return operations.find((o) => isRunning(o) && o.drones.some((d) => d.droneId === droneId)) ?? null;
	}

	/**
	 * Why the action (a key of ACTIONS, or EDIT) is not possible now; null when it is.
	 * operations: all of them, since a drone in another running operation blocks START.
	 */
	function blockReason(action, operation, operations = []) {
		const { status } = operation;
		if (ENDED_REASONS[status]) {
			return ENDED_REASONS[status];
		}
		if (action === 'EDIT') {
			return status === 'PLANNED' ? null : 'Yalnızca planlanan operasyon düzenlenebilir';
		}
		if (action === 'START') {
			if (status !== 'PLANNED') {
				return 'Operasyon zaten başlatıldı';
			}
			const busy = operation.drones
				.map(({ droneId }) => ({ droneId, other: runningOperationOf(droneId, operations) }))
				.filter(({ other }) => other !== null && other.id !== operation.id)
				.map(({ droneId, other }) => `${droneName(droneId)} şu anda "${other.name}" operasyonunda`);
			return busy.length > 0 ? busy.join('; ') : null;
		}
		if (status === 'PLANNED') {
			return 'Operasyon henüz başlatılmadı';
		}
		if (action === 'PAUSE' && status === 'PAUSED') {
			return 'Operasyon zaten duraklatıldı';
		}
		if (action === 'RESUME' && status === 'ACTIVE') {
			return 'Operasyon duraklatılmadı, zaten sürüyor';
		}
		return null;
	}

	/** Why the operation cannot be replayed (replay.js), or null: it needs to have been started. */
	function replayBlockReason(operation) {
		if (operation.startedAt) {
			return null;
		}
		return operation.status === 'PLANNED' ? 'Operasyon henüz başlatılmadı, kayıtlı uçuş yok'
			: 'Operasyon hiç başlatılmadı, kayıtlı uçuş yok';
	}

	/** "3 İHA, 2 görev": the drones, and how many of them fly a mission. */
	function sizeText(operation) {
		const withMission = operation.drones.filter((d) => d.missionId != null).length;
		return `${operation.drones.length} İHA, ${withMission} görev`;
	}

	/** The question of the confirm box: what happens to which operation and to its drones. */
	function confirmText(action, operation) {
		const { name } = operation;
		const size = sizeText(operation);
		switch (action) {
			case 'START': {
				const spares = operation.drones.filter((d) => d.missionId == null).length;
				return `${name} başlatılacak: ${size}.`
					+ (operation.drones.length > spares
						? " Yerdeki İHA'lar kalkıp görevine başlar, havadakiler görevini alır." : '')
					+ (spares > 0 ? ` Görevsiz ${spares} İHA'ya komut gitmez.` : '');
			}
			case 'PAUSE':
				return `${name} duraklatılacak: ${size}. Süren görev başlatmaları iptal edilir, `
					+ "havadaki İHA'lar bulundukları yerde bekler.";
			case 'RESUME':
				return `${name} devam ettirilecek: ${size}. Havadaki İHA'lar görevine devam eder, `
					+ 'başlamamış görevler başlatılır.';
			case 'COMPLETE':
				return `${name} tamamlanacak: ${size}. Tamamlanan operasyon yeniden başlatılamaz.`;
			case 'ABORT':
				return `${name} iptal edilecek: ${size}. Süren görev başlatmaları iptal edilir, `
					+ "havadaki İHA'lar eve döner. İptal edilen operasyon yeniden başlatılamaz.";
			default:
				throw new Error(`Unknown action ${action}`);
		}
	}

	/** "T+00:14:32"; the hours go past 99 when they have to. */
	function formatElapsed(ms) {
		const total = Math.max(0, Math.floor(ms / 1000));
		const pad = (n) => String(n).padStart(2, '0');
		return `T+${pad(Math.floor(total / 3600))}:${pad(Math.floor((total % 3600) / 60))}:${pad(total % 60)}`;
	}

	/** The time since the start, up to the end of an ended operation; null before the start. */
	function elapsedText(operation, nowMs) {
		if (!operation.startedAt) {
			return null;
		}
		const until = operation.endedAt ? Date.parse(operation.endedAt) : nowMs;
		return formatElapsed(until - Date.parse(operation.startedAt));
	}

	/** What happened to a drone, to be put after its name; the reason is never shortened. */
	function outcomeText(result, commandLabel) {
		const command = result.command ? commandLabel(result.command) : 'Komut';
		const what = {
			SENT: `: ${command} gönderildi`,
			REJECTED: `: ${command} reddedildi`,
			SKIPPED: ' atlandı',
			DEFERRED: `: ${command} ertelendi`,
		}[result.outcome] ?? `: ${result.outcome}`;
		return what + (result.reason ? `: ${result.reason}` : '')
			+ (result.launchCancelled ? ' (süren görev başlatması iptal edildi)' : '');
	}

	/**
	 * The results as lines, "IHA-1, IHA-2: Bekle gönderildi": drones with the same result share one.
	 * commandLabel(type) names a command.
	 */
	function resultLines(results, commandLabel) {
		const dronesByText = new Map();
		results.forEach((result) => {
			const text = outcomeText(result, commandLabel);
			dronesByText.set(text, [...(dronesByText.get(text) ?? []), droneName(result.droneId)]);
		});
		return [...dronesByText].map(([text, names]) => names.join(', ') + text);
	}

	/** Whether the results need the operator's attention. */
	function hasRejection(results) {
		return results.some((r) => r.outcome === 'REJECTED');
	}

	/** Running ones first, then the planned, then the ended; the newest first within each. */
	function sorted(operations) {
		const rank = { ACTIVE: 0, PAUSED: 0, PLANNED: 1 };
		return [...operations].sort((a, b) => (rank[a.status] ?? 2) - (rank[b.status] ?? 2) || b.id - a.id);
	}

	/**
	 * The running (ACTIVE or PAUSED) operations for the top bar, which shows the first one: the ACTIVE
	 * before the PAUSED, the latest started first within each.
	 */
	function topbarOperations(operations) {
		const rank = { ACTIVE: 0, PAUSED: 1 };
		return operations.filter(isRunning)
			.sort((a, b) => rank[a.status] - rank[b.status]
				|| Date.parse(b.startedAt) - Date.parse(a.startedAt) || b.id - a.id);
	}

	/** known with the added events, each once, newest first (as the core orders them), at most limit. */
	function mergeEvents(known, added, limit) {
		const byId = new Map([...known, ...added].map((event) => [event.id, event]));
		return [...byId.values()]
			.sort((a, b) => Date.parse(b.at) - Date.parse(a.at) || b.id - a.id)
			.slice(0, limit);
	}

	/**
	 * What takes an operation from its stored drones to the form's: both are [{ droneId, missionId }]. A
	 * changed mission is a removal and an addition, since the core has no request for it.
	 */
	function memberChanges(stored, wanted) {
		const same = (a, b) => a.droneId === b.droneId && (a.missionId ?? null) === (b.missionId ?? null);
		return {
			remove: stored.filter((s) => !wanted.some((w) => same(s, w))).map((s) => s.droneId),
			add: wanted.filter((w) => !stored.some((s) => same(s, w)))
				.map((w) => ({ droneId: w.droneId, missionId: w.missionId ?? null })),
		};
	}

	root.OtonomOperationLogic = {
		STATUS_LABELS,
		STATUS_BADGES,
		PRIMARY_ACTIONS,
		ACTIONS,
		runningOperationOf,
		blockReason,
		replayBlockReason,
		confirmText,
		formatElapsed,
		elapsedText,
		resultLines,
		hasRejection,
		sorted,
		topbarOperations,
		mergeEvents,
		memberChanges,
	};
})(typeof window !== 'undefined' ? window : globalThis);
