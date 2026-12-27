'use strict';

/*
 * Operations on the map page, used by map.js through window.OtonomOperations.attach(paneEl, hooks).
 *
 * The "Operasyonlar" drawer lists the operations (GET /api/operations, /topic/operations), filtered by
 * status. Choosing one shows its drones, the buttons of its life cycle and its event log
 * (GET /api/operations/{id}/events, followed live); "Yeni operasyon" and "Düzenle" (PLANNED only) open
 * the form instead. Every life cycle button asks for a confirmation below the buttons; what the change
 * did for each drone is shown in a toast, and the core writes it into the log.
 *
 * The top bar shows the ACTIVE operation started last with its running time. An operation's drones and
 * missions are stored one request at a time; when one fails, the form knows what was stored, so saving
 * again goes on from there.
 *
 * "Tekrar" opens the flight replay (replay.js) of an operation that was started, ended or not. While a replay is open
 * the life cycle buttons are off, since they send commands.
 *
 * The decisions and texts are in operation-logic.js. The messages of /topic/operations are described in
 * docs/contracts/operation-events-v1.md.
 */
window.OtonomOperations = (() => {
	const Logic = window.OtonomOperationLogic;
	const Ui = window.OtonomUi;
	const Layout = window.OtonomLayout;
	const Commands = window.OtonomCommands;
	const NAME_MAX_LENGTH = 100;
	const OBJECTIVE_MAX_LENGTH = 500;
	const EVENT_LIMIT = 200;
	const BUSY = 'İşlem sürüyor';
	const ANSWER_FIRST = 'Önce açık onayı yanıtlayın';
	const NOT_STARTED = 'T+ —';

	/** Rejects with the ProblemDetail's detail as the message. */
	async function request(url, method = 'GET', body = undefined) {
		let response;
		try {
			response = await fetch(url, {
				method,
				headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
				body: body === undefined ? undefined : JSON.stringify(body),
			});
		} catch {
			throw new Error('Sunucuya ulaşılamadı');
		}
		if (response.status === 204) {
			return null;
		}
		let answer = null;
		try {
			answer = await response.json();
		} catch {
			// No JSON body; the HTTP status says enough.
		}
		if (!response.ok) {
			throw new Error(answer?.detail ?? `HTTP ${response.status}`);
		}
		return answer;
	}

	function element(tag, className, text) {
		const el = document.createElement(tag);
		el.className = className;
		if (text !== undefined) {
			el.textContent = text;
		}
		return el;
	}

	/** Turns a control off with its reason as the tooltip, or on again (reason null). */
	function setBlocked(control, reason) {
		control.disabled = reason !== null;
		control.title = reason ?? '';
	}

	const MARKUP = `
		<div class="operation-toolbar">
			<select class="operation-filter" aria-label="Duruma göre filtre">
				<option value="">Tüm durumlar</option>
				${Object.entries(Logic.STATUS_LABELS)
					.map(([status, text]) => `<option value="${status}">${text}</option>`).join('')}
			</select>
			<button type="button" class="operation-new">YENİ OPERASYON</button>
		</div>
		<ul class="operation-list"></ul>
		<div class="operation-detail" hidden>
			<div class="operation-head">
				<h3 class="operation-name"></h3>
				<span class="pill operation-status"></span>
				<span class="operation-elapsed num"></span>
			</div>
			<p class="operation-objective"></p>
			<div class="operation-schedule" hidden>
				<div class="operation-planned"></div>
				<div class="operation-countdown num" role="status"></div>
				<ul class="operation-failures"></ul>
			</div>
			<div class="operation-approval" hidden></div>
			<ul class="operation-drones"></ul>
			<div class="operation-buttons">
				${Object.entries(Logic.ACTIONS)
					.map(([action, { button }]) => `<button type="button" data-action="${action}">${Ui.upper(button)}</button>`).join('')}
				<button type="button" class="operation-edit">DÜZENLE</button>
				<button type="button" class="operation-replay ghost">TEKRAR</button>
				<a class="operation-report">RAPOR</a>
			</div>
			<div class="mission-reason operation-command-reason" hidden></div>
			<div class="operation-confirm" hidden>
				<div class="text"></div>
				<div class="conflict-warnings" hidden></div>
				<label class="operation-field operation-actor"><span class="label">ADINIZ</span>
					<input type="text" maxlength="100" autocomplete="name"></label>
				<label class="operation-field operation-reason"><span class="label">RED SEBEBİ</span>
					<input type="text" maxlength="500"></label>
				<div class="mission-reason operation-confirm-reason" hidden></div>
				<label class="control-row switch operation-return">
					<span>Tüm İHA'ları eve döndür</span>
					<input type="checkbox" role="switch">
					<span class="switch-track" aria-hidden="true"></span>
				</label>
				<div class="confirm-actions">
					<button type="button" class="confirm-yes primary"></button>
					<button type="button" class="confirm-raise" hidden></button>
					<button type="button" class="confirm-no ghost">VAZGEÇ</button>
				</div>
			</div>
			<div class="mission-error operation-error" role="alert" hidden></div>
			<h4 class="pane-group-title">OLAY GÜNLÜĞÜ</h4>
			<ul class="operation-events"></ul>
		</div>
		<form class="operation-form" novalidate hidden>
			<h3 class="operation-name operation-form-title"></h3>
			<label class="operation-field"><span class="label">AD</span>
				<input type="text" class="operation-form-name" maxlength="${NAME_MAX_LENGTH}"></label>
			<label class="operation-field"><span class="label">AMAÇ</span>
				<input type="text" class="operation-form-objective" maxlength="${OBJECTIVE_MAX_LENGTH}"
					placeholder="İsteğe bağlı"></label>
			<label class="operation-field"><span class="label">PLANLANAN BAŞLANGIÇ (yerel saat, isteğe bağlı)</span>
				<input type="datetime-local" class="operation-form-start"></label>
			<label class="control-row switch operation-form-auto">
				<span>Kontroller geçerse otomatik başlat</span>
				<input type="checkbox" role="switch">
				<span class="switch-track" aria-hidden="true"></span>
			</label>
			<div class="mission-reason operation-auto-note"></div>
			<span class="label">İHA'LAR VE GÖREVLERİ</span>
			<ul class="operation-members"></ul>
			<div class="operation-add">
				<select aria-label="Eklenecek İHA"></select>
				<button type="button">İHA EKLE</button>
			</div>
			<div class="operation-form-actions">
				<button type="submit" class="primary">KAYDET</button>
				<button type="button" class="operation-form-cancel ghost">VAZGEÇ</button>
			</div>
			<div class="mission-reason operation-save-reason" hidden></div>
			<div class="operation-confirm operation-discard" hidden>
				<div class="text">Kaydedilmemiş değişiklikler silinecek.</div>
				<div class="confirm-actions">
					<button type="button" class="confirm-yes primary">DEĞİŞİKLİKLERİ SİL</button>
					<button type="button" class="confirm-no ghost">DÜZENLEMEYE DÖN</button>
				</div>
			</div>
			<div class="mission-error operation-form-error" role="alert" hidden></div>
		</form>`;

	/**
	 * hooks.drones(): [{ droneId, label, online }]; hooks.droneColor(id), hooks.droneLabel(id).
	 * hooks.missions(): the stored missions (MissionDto).
	 * hooks.onChanged(): after the operations changed, for the selected drone's card.
	 * hooks.commandBlock(): why no command can be given now (a flight replay is open), or null; after it changed
	 * map.js calls refreshBlock().
	 * hooks.startReplay(id): opens the operation's replay, rejects with the reason; hooks.replayedId(): the one open, or null.
	 * hooks.onResult({ operationId, title, status, lines, rejected }): what a change did for each drone, for a toast.
	 */
	function attach(paneEl, hooks) {
		/** id -> OperationDto */
		const operations = new Map();
		let selectedId = null;
		let events = [];
		let eventsError = null;
		/** The open confirm box: { id, action }, or null. */
		let confirm = null;
		let busy = false;
		let error = null;
		/** The replay of an operation is being opened. */
		let replayLoading = false;
		/** The open form (see openForm), or null. */
		let form = null;
		let loadId = 0;
		/** Messages received while the list is loading; applied after it, so none is lost. */
		let pendingMessages = null;

		paneEl.innerHTML = MARKUP;
		const $ = (selector) => paneEl.querySelector(selector);
		const filterEl = $('.operation-filter');
		const newEl = $('.operation-new');
		const listEl = $('.operation-list');
		const detailEl = $('.operation-detail');
		const detailNameEl = detailEl.querySelector('.operation-name');
		const detailElapsedEl = $('.operation-elapsed');
		const objectiveTextEl = $('.operation-objective');
		const dronesEl = $('.operation-drones');
		const actionButtons = [...detailEl.querySelectorAll('[data-action]')];
		const editEl = $('.operation-edit');
		const replayEl = $('.operation-replay');
		const commandReasonEl = $('.operation-command-reason');
		const confirmEl = detailEl.querySelector('.operation-confirm');
		const confirmYesEl = confirmEl.querySelector('.confirm-yes');
		const confirmNoEl = confirmEl.querySelector('.confirm-no');
		const confirmWarningsEl = confirmEl.querySelector('.conflict-warnings');
		const confirmRaiseEl = confirmEl.querySelector('.confirm-raise');
		const actorRowEl = $('.operation-actor');
		const actorEl = actorRowEl.querySelector('input');
		const reasonRowEl = $('.operation-reason');
		const reasonEl = reasonRowEl.querySelector('input');
		const confirmReasonEl = $('.operation-confirm-reason');
		const reportEl = $('.operation-report');
		const scheduleEl = $('.operation-schedule');
		const plannedEl = $('.operation-planned');
		const countdownEl = $('.operation-countdown');
		const failuresEl = $('.operation-failures');
		const approvalEl = $('.operation-approval');
		const startEl = $('.operation-form-start');
		const autoRowEl = $('.operation-form-auto');
		const autoEl = autoRowEl.querySelector('input');
		const autoNoteEl = $('.operation-auto-note');
		const promptEl = document.querySelector('.start-prompt');
		const promptTextEl = promptEl.querySelector('.text');
		const promptCountEl = promptEl.querySelector('.countdown');
		const promptWarningsEl = promptEl.querySelector('.conflict-warnings');
		const promptStartEl = promptEl.querySelector('.confirm-yes');
		/** Operations whose start prompt was closed; shown again when they become ready anew. */
		const dismissed = new Set();
		/** The operation the start prompt asks about, with the warnings fetched for it. */
		let prompted = { id: null, conflicts: [] };
		const returnRowEl = $('.operation-return');
		const returnEl = returnRowEl.querySelector('input');
		const errorEl = $('.operation-error');
		const eventsEl = $('.operation-events');
		const formEl = $('.operation-form');
		const formTitleEl = $('.operation-form-title');
		const nameEl = $('.operation-form-name');
		const objectiveEl = $('.operation-form-objective');
		const membersEl = $('.operation-members');
		const addSelectEl = $('.operation-add select');
		const addEl = $('.operation-add button');
		const saveEl = formEl.querySelector('[type="submit"]');
		const cancelEl = $('.operation-form-cancel');
		const saveReasonEl = $('.operation-save-reason');
		const discardEl = $('.operation-discard');
		const formErrorEl = $('.operation-form-error');
		const topbarEl = document.querySelector('.topbar-operation');
		const topbarNameEl = topbarEl.querySelector('.operation-title');
		const topbarPausedEl = topbarEl.querySelector('.operation-paused');
		const topbarElapsedEl = topbarEl.querySelector('.num');

		filterEl.addEventListener('change', renderList);
		newEl.addEventListener('click', () => leaveForm(() => openForm(null)));
		editEl.addEventListener('click', () => openForm(operations.get(selectedId)));
		replayEl.addEventListener('click', openReplay);
		actionButtons.forEach((button) => button.addEventListener('click', () => ask(button.dataset.action)));
		confirmYesEl.addEventListener('click', () => carryOut(false));
		confirmRaiseEl.addEventListener('click', () => carryOut(true));
		confirmNoEl.addEventListener('click', cancelConfirm);
		actorEl.addEventListener('input', renderConfirmInputs);
		reasonEl.addEventListener('input', renderConfirmInputs);
		startEl.addEventListener('input', renderForm);
		autoEl.addEventListener('change', renderForm);
		promptStartEl.addEventListener('click', startPrompted);
		promptEl.querySelector('.prompt-details').addEventListener('click', () => {
			const id = prompted.id;
			Layout.open('operations');
			leaveForm(() => select(id));
		});
		promptEl.querySelector('.prompt-close').addEventListener('click', () => {
			dismissed.add(prompted.id);
			renderPrompt();
		});
		formEl.addEventListener('submit', (event) => {
			event.preventDefault();
			save();
		});
		nameEl.addEventListener('input', renderForm);
		addEl.addEventListener('click', addMember);
		cancelEl.addEventListener('click', () => leaveForm(() => {}));
		discardEl.querySelector('.confirm-yes').addEventListener('click', () => {
			const next = form.discarding;
			closeForm();
			next();
		});
		discardEl.querySelector('.confirm-no').addEventListener('click', keepForm);

		// --- Data ------------------------------------------------------------------------

		/** Replaces the list with the server's; the newest of overlapping loads counts. */
		async function load() {
			const id = ++loadId;
			pendingMessages ??= [];
			let list = null;
			try {
				list = await request('/api/operations');
			} catch (e) {
				console.error('Operasyonlar alınamadı:', e);
			}
			if (id !== loadId) {
				return;
			}
			if (list) {
				operations.clear();
				list.forEach((operation) => operations.set(operation.id, operation));
			}
			const messages = pendingMessages;
			pendingMessages = null;
			messages.forEach(apply);
			changed();
			if (selectedId !== null) {
				loadEvents();
			}
		}

		async function loadEvents() {
			const id = selectedId;
			let list = [];
			let failure = null;
			try {
				list = await request(`/api/operations/${id}/events?limit=${EVENT_LIMIT}`);
			} catch (e) {
				failure = `Olay günlüğü alınamadı: ${e.message}`;
			}
			if (id === selectedId) {
				// Merged: events may have arrived on the topic meanwhile.
				events = Logic.mergeEvents(events, list, EVENT_LIMIT);
				eventsError = failure;
				renderEvents();
			}
		}

		/** A message of /topic/operations: { operation }, { deletedId } or { event }; others are ignored. */
		function handleMessage(message) {
			if (message.event) {
				if (message.event.operationId === selectedId) {
					events = Logic.mergeEvents(events, [message.event], EVENT_LIMIT);
					renderEvents();
				}
			} else if (pendingMessages) {
				pendingMessages.push(message);
			} else {
				const before = message.operation ? operations.get(message.operation.id) : null;
				apply(message);
				changed();
				if (before) {
					warnAbout(before, operations.get(before.id));
				}
			}
		}

		/** A toast when a mission change dropped the approval, or a scheduled operation is blocked or missed. */
		function warnAbout(before, after) {
			if (after && Logic.approvalDropped(before, after)) {
				hooks.onResult({ operationId: after.id, title: after.name, rejected: true,
					status: 'Onay düştü', lines: [after.approval.rejectionReason] });
			}
			const state = after?.schedule?.state;
			if (state === before.schedule?.state) {
				return;
			}
			if (state === 'READY') {
				dismissed.delete(after.id);
				renderPrompt();
			}
			if (state === 'BLOCKED' || state === 'MISSED') {
				hooks.onResult({ operationId: after.id, title: after.name, rejected: true,
					status: state === 'MISSED' ? 'Zamanı geçti' : 'Kontrol geçmedi',
					lines: state === 'MISSED' ? ['Planlanan başlangıç zamanı geçti; operasyon başlatılmadı']
						: after.schedule.preflightFailures });
			}
		}

		function apply(message) {
			if (message.operation) {
				store(message.operation);
			} else if (message.deletedId != null) {
				operations.delete(message.deletedId);
			}
		}

		/** The answer of a request and the topic's message may cross: an older state never replaces a newer one. */
		function store(operation) {
			const known = operations.get(operation.id);
			if (!known || Date.parse(operation.updatedAt) >= Date.parse(known.updatedAt)) {
				operations.set(operation.id, operation);
			}
		}

		function changed() {
			if (selectedId !== null && !operations.has(selectedId)) {
				selectedId = null;
				confirm = null;
				error = null;
			}
			// Somebody else changed it meanwhile; a request under way brings its own answer.
			if (confirm && !busy && blockReason(confirm.action, operations.get(confirm.id)) !== null) {
				confirm = null;
			}
			render();
			hooks.onChanged();
		}

		/** The missions changed: their names, and the drones whose mission was deleted (the topic does not tell). */
		function missionsChanged() {
			const known = new Set(hooks.missions().map((m) => m.id));
			const isOrphan = (drone) => drone.missionId != null && !known.has(drone.missionId);
			if ([...operations.values()].some((o) => o.drones.some(isOrphan))) {
				load();
			}
			const orphans = form?.members.filter(isOrphan) ?? [];
			if (orphans.length > 0) {
				orphans.forEach((member) => {
					member.missionId = null;
				});
				form.error = `Görevi silindiği için yedek yapıldı: ${
					orphans.map((m) => hooks.droneLabel(m.droneId)).join(', ')}`;
			}
			render();
		}

		// --- List and detail -----------------------------------------------------------------

		function render() {
			renderList();
			renderDetail();
			if (form) {
				renderMembers();
				renderForm();
			}
		}

		function renderList() {
			const focusedId = document.activeElement?.closest?.('.operation-row')?.dataset.id;
			const shown = Logic.sorted(operations.values())
				.filter((o) => filterEl.value === '' || o.status === filterEl.value);
			listEl.replaceChildren(...(shown.length > 0 ? shown.map(listItem) : [element('li', 'empty',
				operations.size === 0 ? 'Kayıtlı operasyon yok' : 'Bu durumda operasyon yok')]));
			if (focusedId) {
				listEl.querySelector(`[data-id="${focusedId}"]`)?.focus({ preventScroll: true });
			}
			tick();
		}

		function listItem(operation) {
			const selected = operation.id === selectedId && !form;
			const row = element('button', `operation-row${selected ? ' selected' : ''}`);
			row.type = 'button';
			row.dataset.id = operation.id;
			row.setAttribute('aria-pressed', String(selected));
			const name = element('span', 'name', operation.name);
			name.title = operation.name;
			const count = element('span', 'count');
			count.append(element('span', 'num', operation.drones.length), element('span', 'unit', 'İHA'));
			row.append(name, statusPill(operation.status), count, element('span', 'elapsed num'));
			row.addEventListener('click', () => leaveForm(() => select(operation.id === selectedId ? null : operation.id)));
			const item = document.createElement('li');
			item.append(row);
			return item;
		}

		function statusPill(status) {
			return element('span', `pill operation-status ${Logic.STATUS_BADGES[status] ?? ''}`,
				Ui.upper(Logic.STATUS_LABELS[status] ?? status));
		}

		/** @param id null: none */
		function select(id) {
			selectedId = id;
			confirm = null;
			error = null;
			events = [];
			eventsError = null;
			render();
			if (id !== null) {
				loadEvents();
				detailEl.scrollIntoView({ block: 'nearest' });
			}
		}

		function blockReason(action, operation) {
			return Logic.blockReason(action, operation, [...operations.values()]);
		}

		function renderDetail() {
			const operation = operations.get(selectedId);
			detailEl.hidden = !operation || form !== null;
			// One filled button (DESIGN.md 1.8): the form's or the chosen operation's, else "Yeni operasyon".
			newEl.classList.toggle('primary', detailEl.hidden && form === null);
			if (!operation) {
				return;
			}
			detailNameEl.textContent = operation.name;
			detailEl.querySelector('.operation-status').replaceWith(statusPill(operation.status));
			objectiveTextEl.textContent = operation.objective ?? '';
			objectiveTextEl.hidden = !operation.objective;
			dronesEl.replaceChildren(...(operation.drones.length === 0 ? [element('li', 'empty', 'Operasyonda İHA yok')]
				: operation.drones.map((drone) => {
					const item = document.createElement('li');
					item.append(swatch(drone.droneId), element('span', 'name', hooks.droneLabel(drone.droneId)),
						element('span', 'mission', drone.missionId == null ? 'Yedek (görevsiz)' : missionName(drone.missionId)));
					return item;
				})));

			const locked = busy ? BUSY : (confirm ? ANSWER_FIRST : null);
			const visible = Logic.VISIBLE_ACTIONS[operation.status] ?? [];
			actionButtons.forEach((button) => {
				const { action } = button.dataset;
				button.hidden = !visible.includes(action);
				if (action === 'REJECT') {
					button.textContent = Ui.upper(operation.status === 'ONAYLANDI' ? 'Onayı geri al' : 'Reddet');
				}
				setBlocked(button, locked ?? blockReason(action, operation) ?? (isFlight(action) ? hooks.commandBlock() : null));
				button.classList.toggle('primary', action === Logic.PRIMARY_ACTIONS[operation.status]);
			});
			editEl.hidden = operation.status !== 'PLANNED';
			const ended = operation.status === 'COMPLETED' || operation.status === 'ABORTED';
			reportEl.hidden = !ended;
			reportEl.href = `report.html?operation=${operation.id}`;
			renderSchedule(operation);
			renderApproval(operation);
			setBlocked(editEl, locked ?? blockReason('EDIT', operation));
			setBlocked(replayEl, locked ?? Logic.replayBlockReason(operation)
				?? (replayLoading ? 'Tekrar açılıyor' : (hooks.replayedId() === operation.id ? 'Bu operasyonun tekrarı açık' : null)));
			replayEl.title ||= 'Kayıtlı uçuşu haritada tekrar oynat';
			// Said once for the buttons that only the replay turns off.
			const replayBlocks = hooks.commandBlock() !== null
				&& visible.some((action) => isFlight(action) && blockReason(action, operation) === null);
			commandReasonEl.textContent = replayBlocks ? hooks.commandBlock() : '';
			commandReasonEl.hidden = !replayBlocks;

			confirmEl.hidden = !confirm;
			if (confirm) {
				confirmEl.querySelector('.text').textContent = Logic.confirmText(confirm.action, operation);
				confirmYesEl.textContent = Ui.upper(confirm.action === 'REJECT' && operation.status === 'ONAYLANDI'
					? 'Onayı geri al' : Logic.ACTIONS[confirm.action].confirm);
				[confirmNoEl, confirmRaiseEl, returnEl, actorEl, reasonEl]
					.forEach((control) => setBlocked(control, busy ? BUSY : null));
				renderConfirmInputs();
				returnRowEl.hidden = confirm.action !== 'COMPLETE';
			}
			// The check before the start (carpisma-uyarisi.md 3.7): warnings and the raise, never blocking.
			const Conflict = window.OtonomConflict;
			const conflicts = confirm?.conflicts ?? [];
			const lines = Conflict.commandWarnings(conflicts, (droneId) => `IHA-${droneId}`);
			const note = Conflict.raiseNote(conflicts, (droneId) => `IHA-${droneId}`);
			confirmWarningsEl.replaceChildren(...[...lines, ...(note ? [note] : [])].map((line) => element('div', '', line)));
			confirmWarningsEl.hidden = lines.length === 0;
			const raise = Conflict.raiseLabel(conflicts);
			confirmRaiseEl.hidden = raise === null;
			confirmRaiseEl.textContent = raise === null ? '' : Ui.upper(raise);
			if (raise !== null && !busy) {
				confirmRaiseEl.title = 'Uyarıdaki İHA\'ların görevleri bu başlatmada yükseltilir; kayıtlı görevler değişmez';
			}
			errorEl.textContent = error ?? '';
			errorEl.hidden = !error;
			renderEvents();
		}

		/** Whether the action sends commands (and is therefore off during a replay). */
		function isFlight(action) {
			return !['SUBMIT', 'APPROVE', 'REJECT'].includes(action);
		}

		/** The name (and the reason of a rejection) an approval step needs; the yes button waits for them. */
		function renderConfirmInputs() {
			if (!confirm) {
				return;
			}
			const needsName = !isFlight(confirm.action);
			const needsReason = confirm.action === 'REJECT';
			actorRowEl.hidden = !needsName;
			reasonRowEl.hidden = !needsReason;
			let missing = null;
			if (needsName && actorEl.value.trim() === '') {
				missing = 'Adınızı yazın';
			} else if (needsReason && reasonEl.value.trim() === '') {
				missing = 'Red sebebini yazın';
			}
			confirmReasonEl.textContent = missing ?? '';
			confirmReasonEl.hidden = missing === null;
			setBlocked(confirmYesEl, busy ? BUSY : missing);
		}

		function dateText(iso) {
			return new Date(iso).toLocaleString('tr-TR', { day: '2-digit', month: '2-digit', year: 'numeric',
				hour: '2-digit', minute: '2-digit' });
		}

		function renderSchedule(operation) {
			const schedule = operation.schedule;
			scheduleEl.hidden = !schedule?.plannedStartAt;
			if (scheduleEl.hidden) {
				return;
			}
			plannedEl.textContent = `Planlanan başlangıç: ${dateText(schedule.plannedStartAt)}`
				+ (schedule.autoStart ? ' · otomatik başlar' : ' · operatör onayıyla');
			const text = Logic.scheduleText(operation, Date.now());
			countdownEl.textContent = text ?? '';
			countdownEl.hidden = text === null;
			countdownEl.classList.toggle('warn', ['BLOCKED', 'MISSED'].includes(schedule.state));
			failuresEl.replaceChildren(...(schedule.preflightFailures ?? []).map((line) => element('li', '', line)));
			failuresEl.hidden = failuresEl.childElementCount === 0;
		}

		function renderApproval(operation) {
			const a = operation.approval ?? {};
			const lines = [];
			if (a.submittedBy && operation.status !== 'PLANNED') {
				lines.push(`Onaya gönderen: ${a.submittedBy} · ${dateText(a.submittedAt)}`);
			}
			if (a.approvedBy) {
				lines.push(`Onaylayan: ${a.approvedBy} · ${dateText(a.approvedAt)}`);
			}
			if (a.rejectedBy && operation.status === 'PLANNED') {
				lines.push(`Reddeden: ${a.rejectedBy} · ${a.rejectionReason}`);
			}
			const items = lines.map((line) => element('div', '', line));
			if (!a.rejectedBy && a.rejectedAt && operation.status === 'PLANNED') {
				items.push(element('div', 'operation-dropped', `${a.rejectionReason} · ${dateText(a.rejectedAt)}`));
			}
			approvalEl.replaceChildren(...items);
			approvalEl.hidden = items.length === 0;
		}

		// --- The start prompt --------------------------------------------------------------------

		function renderPrompt() {
			const operation = Logic.promptOperation([...operations.values()], Date.now(), dismissed);
			promptEl.hidden = operation === null;
			if (operation === null) {
				prompted = { id: null, conflicts: [] };
				return;
			}
			if (prompted.id !== operation.id) {
				const asked = { id: operation.id, conflicts: [] };
				prompted = asked;
				// A failed check never holds the start up: no warnings then.
				request(`/api/operations/${asked.id}/conflicts`).then((conflicts) => {
					if (prompted === asked && conflicts?.length) {
						asked.conflicts = conflicts;
						renderPrompt();
					}
				}).catch(() => {});
			}
			promptTextEl.textContent = Logic.confirmText('START', operation);
			promptCountEl.textContent = Logic.scheduleText(operation, Date.now());
			const lines = window.OtonomConflict.commandWarnings(prompted.conflicts, (droneId) => `IHA-${droneId}`);
			promptWarningsEl.replaceChildren(...lines.map((line) => element('div', '', line)));
			promptWarningsEl.hidden = lines.length === 0;
			setBlocked(promptStartEl, busy ? BUSY : blockReason('START', operation) ?? hooks.commandBlock());
		}

		function startPrompted() {
			const operation = operations.get(prompted.id);
			if (operation) {
				send(operation.id, 'START', undefined);
			}
		}

		function missionName(missionId) {
			return hooks.missions().find((m) => m.id === missionId)?.name ?? `Görev ${missionId}`;
		}

		function swatch(droneId) {
			const el = element('span', 'swatch');
			el.style.background = hooks.droneColor(droneId);
			return el;
		}

		function renderEvents() {
			const note = eventsError ?? (events.length === 0 ? 'Henüz olay yok' : null);
			eventsEl.replaceChildren(...(note ? [element('li', 'empty', note)] : []), ...events.map((event) => {
				const at = new Date(event.at);
				const time = element('time', 'num', timeText(at));
				time.dateTime = event.at;
				time.title = `${at.toLocaleString('tr-TR')} (yerel saat)`;
				// Empty for an event about the whole operation, so the summaries stay in one column.
				const drone = element('span', 'drone mono', event.droneLabel ?? '');
				// A missing or unknown severity counts as INFO (docs/contracts/operation-events-v1.md).
				const error = event.severity === 'ERROR';
				const item = element('li', error ? 'is-error' : '');
				const summary = element('span', 'summary', event.summary);
				if (!error) {
					// Cut to one line by the CSS; an ERROR line is written out in full instead.
					summary.title = event.summary;
				}
				item.append(time, drone, summary);
				return item;
			}));
		}

		/** Local time as in the top bar; an event of another day carries its date. */
		function timeText(at) {
			const time = at.toLocaleTimeString('tr-TR', { hour12: false });
			return at.toDateString() === new Date().toDateString() ? time
				: `${at.toLocaleDateString('tr-TR', { day: '2-digit', month: '2-digit' })} ${time}`;
		}

		/** The running times, every second; nothing else is touched. */
		function tick() {
			const now = Date.now();
			const elapsed = (operation) => Logic.elapsedText(operation, now) ?? NOT_STARTED;
			listEl.querySelectorAll('.operation-row').forEach((row) => {
				row.querySelector('.elapsed').textContent = elapsed(operations.get(Number(row.dataset.id)));
			});
			if (operations.has(selectedId)) {
				const selected = operations.get(selectedId);
				detailElapsedEl.textContent = elapsed(selected);
				countdownEl.textContent = Logic.scheduleText(selected, now) ?? '';
			}
			renderPrompt();

			// An ACTIVE or PAUSED operation; a paused one keeps its label, marked DURAKLATILDI.
			const running = Logic.topbarOperations([...operations.values()]);
			topbarEl.hidden = running.length === 0;
			if (running.length > 0) {
				const paused = running[0].status === 'PAUSED';
				topbarNameEl.textContent = Ui.upper(running[0].name);
				topbarPausedEl.hidden = !paused;
				topbarElapsedEl.textContent = elapsed(running[0]) + (running.length > 1 ? ` +${running.length - 1}` : '');
				topbarEl.setAttribute('aria-label', paused ? 'Duraklatılmış operasyon' : 'Aktif operasyon');
				topbarEl.title = running.map((o) => `${o.name} · ${Logic.STATUS_LABELS[o.status]} · ${elapsed(o)}`)
					.join('\n');
			}
		}

		// --- Life cycle ------------------------------------------------------------------------

		function ask(action) {
			const asked = { id: selectedId, action, conflicts: [] };
			confirm = asked;
			error = null;
			returnEl.checked = false;
			actorEl.value = savedName();
			reasonEl.value = '';
			renderDetail();
			confirmEl.scrollIntoView({ block: 'nearest' });
			(isFlight(action) ? confirmYesEl : actorEl).focus();
			if (action === 'START') {
				// A failed check never holds the start up: no warnings then.
				request(`/api/operations/${asked.id}/conflicts`).then((conflicts) => {
					if (confirm === asked && conflicts?.length) {
						asked.conflicts = conflicts;
						renderDetail();
					}
				}).catch(() => {});
			}
		}

		async function openReplay() {
			const id = selectedId;
			replayLoading = true;
			error = null;
			renderDetail();
			let failure = null;
			try {
				await hooks.startReplay(id);
			} catch (e) {
				failure = `Tekrar açılamadı: ${e.message}`;
			}
			replayLoading = false;
			if (selectedId === id) {
				error = failure;
			}
			renderDetail();
		}

		function cancelConfirm() {
			if (busy) {
				return;
			}
			const { action } = confirm;
			confirm = null;
			renderDetail();
			actionButtons.find((button) => button.dataset.action === action).focus();
		}

		/** The name the operator typed last, so it is not typed for every step. */
		function savedName() {
			try {
				return localStorage.getItem('otonom.operator') ?? '';
			} catch {
				return '';
			}
		}

		/** @param raised true: the start's "+30 m irtifayla gönder" (every warned drone's mission raised once) */
		function carryOut(raised) {
			if (busy || (isFlight(confirm.action) && hooks.commandBlock() !== null)) {
				return;
			}
			const { id, action, conflicts } = confirm;
			let body;
			if (action === 'COMPLETE') {
				body = { returnHome: returnEl.checked };
			} else if (raised && action === 'START' && conflicts?.length) {
				body = { altOffsetsM: window.OtonomConflict.raiseOffsets(conflicts) };
			} else if (!isFlight(action)) {
				body = { by: actorEl.value.trim() };
				if (action === 'REJECT') {
					body.reason = reasonEl.value.trim();
				}
				try {
					localStorage.setItem('otonom.operator', body.by);
				} catch {
					// See savedName().
				}
			}
			send(id, action, body);
		}

		async function send(id, action, body) {
			if (busy) {
				return;
			}
			const { path, done } = Logic.ACTIONS[action];
			busy = true;
			renderDetail();
			renderPrompt();
			try {
				const answer = await request(`/api/operations/${id}/${path}`, 'POST', body);
				// The approval steps answer with the operation alone: nothing is sent to the drones.
				const change = isFlight(action) ? answer : { operation: answer, results: [] };
				store(change.operation);
				hooks.onResult({
					operationId: id,
					title: change.operation.name,
					status: done,
					lines: Logic.resultLines(change.results, (type) => Commands.TYPE_LABELS[type] ?? type),
					rejected: Logic.hasRejection(change.results),
				});
			} catch (e) {
				if (selectedId === id && !form && Layout.current() === 'operations') {
					error = e.message;
				} else {
					hooks.onResult({ operationId: id, title: operations.get(id)?.name ?? 'Operasyon',
						status: 'Gönderilemedi', lines: [e.message], rejected: true });
				}
			} finally {
				busy = false;
				// Another operation may have been chosen meanwhile, with a confirm box of its own.
				if (confirm?.id === id) {
					confirm = null;
				}
				changed();
			}
		}

		// --- Form ------------------------------------------------------------------------------

		/** operation: a PLANNED one to edit, or null for a new one. */
		function openForm(operation) {
			confirm = null;
			const drones = (operation?.drones ?? []).map(({ droneId, missionId }) => ({ droneId, missionId }));
			form = {
				id: operation?.id ?? null,
				/** The fields and drones this form knows to be stored; save() sends the difference to them. */
				storedFields: { name: operation?.name ?? '', objective: operation?.objective ?? '',
					start: localInput(operation?.schedule?.plannedStartAt), auto: operation?.schedule?.autoStart ?? false },
				stored: drones,
				/** The drones as chosen in the form. */
				members: drones.map((drone) => ({ ...drone })),
				busy: false,
				error: null,
				/** What comes next once the operator agrees to lose the changes; the question is open while set. */
				discarding: null,
			};
			nameEl.value = form.storedFields.name;
			objectiveEl.value = form.storedFields.objective;
			startEl.value = form.storedFields.start;
			autoEl.checked = form.storedFields.auto;
			formEl.hidden = false;
			render();
			formEl.scrollIntoView({ block: 'nearest' });
			nameEl.focus();
		}

		function closeForm() {
			form = null;
			formEl.hidden = true;
			render();
		}

		/** An instant as the value of a datetime-local input, "" for none. */
		function localInput(iso) {
			if (!iso) {
				return '';
			}
			const date = new Date(iso);
			return new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
		}

		function fields() {
			syncAutoStart();
			return { name: nameEl.value.trim(), objective: objectiveEl.value.trim(), start: startEl.value,
				auto: autoEl.checked };
		}

		/** Keeps the switch itself at the value that is sent; returns why it is locked, or null. */
		function syncAutoStart() {
			const state = Logic.autoStartSwitch(startEl.value, autoEl.checked);
			autoEl.checked = state.checked;
			return state.blocked;
		}

		function fieldsChanged() {
			const now = fields();
			return Object.entries(now).some(([key, value]) => value !== form.storedFields[key]);
		}

		function isDirty() {
			const { remove, add } = Logic.memberChanges(form.stored, form.members);
			return fieldsChanged() || remove.length > 0 || add.length > 0;
		}

		/** Closes the form, if one is open, and goes on; asks first when that loses changes. */
		function leaveForm(next) {
			if (form?.busy) {
				return;
			}
			if (form && isDirty()) {
				form.discarding = next;
				renderForm();
				discardEl.scrollIntoView({ block: 'nearest' });
				discardEl.querySelector('.confirm-yes').focus();
				return;
			}
			if (form) {
				closeForm();
			}
			next();
		}

		function keepForm() {
			form.discarding = null;
			renderForm();
			nameEl.focus();
		}

		function addMember() {
			const droneId = Number(addSelectEl.value);
			form.members.push({ droneId, missionId: null });
			form.members.sort((a, b) => a.droneId - b.droneId);
			renderMembers();
			renderForm();
			membersEl.querySelector(`[data-drone-id="${droneId}"] select`).focus();
		}

		function renderMembers() {
			const signature = JSON.stringify([form.members, form.busy, hooks.missions().map((m) => [m.id, m.name])]);
			if (membersEl.dataset.signature === signature) {
				// An unrelated update must not close an open select.
				return;
			}
			membersEl.dataset.signature = signature;
			membersEl.replaceChildren(...(form.members.length > 0 ? form.members.map(memberItem)
				: [element('li', 'empty', 'Henüz İHA eklenmedi')]));
		}

		function memberItem(member) {
			const label = hooks.droneLabel(member.droneId);
			const missionEl = document.createElement('select');
			missionEl.setAttribute('aria-label', `${label} görevi`);
			missionEl.append(new Option('Yedek (görevsiz)', ''),
				...hooks.missions().map((m) => new Option(m.name, String(m.id))));
			missionEl.value = member.missionId == null ? '' : String(member.missionId);
			setBlocked(missionEl, form.busy ? BUSY : null);
			missionEl.addEventListener('change', () => {
				member.missionId = missionEl.value === '' ? null : Number(missionEl.value);
			});
			const removeEl = element('button', 'row-icon');
			removeEl.type = 'button';
			removeEl.innerHTML = '<svg class="icon" aria-hidden="true"><use href="#i-close"/></svg>';
			removeEl.setAttribute('aria-label', `${label} çıkar`);
			setBlocked(removeEl, form.busy ? BUSY : null);
			removeEl.addEventListener('click', () => {
				form.members = form.members.filter((m) => m !== member);
				renderMembers();
				renderForm();
				addSelectEl.focus();
			});
			const item = document.createElement('li');
			item.dataset.droneId = member.droneId;
			item.append(swatch(member.droneId), element('span', 'name', label), missionEl, removeEl);
			return item;
		}

		/** Everything of the form but its drones, whose selects renderMembers() keeps in place. */
		function renderForm() {
			formTitleEl.textContent = form.id === null ? 'Yeni operasyon' : 'Operasyonu düzenle';
			const candidates = hooks.drones().filter((d) => !form.members.some((m) => m.droneId === d.droneId))
				.sort((a, b) => a.droneId - b.droneId);
			const signature = candidates.map((d) => `${d.droneId}:${d.online}`).join() || 'none';
			if (addSelectEl.dataset.signature !== signature) {
				const chosen = addSelectEl.value;
				addSelectEl.replaceChildren(...(candidates.length === 0 ? [new Option('Eklenecek İHA yok', '')]
					: candidates.map((d) => new Option(d.online ? d.label : `${d.label} (çevrimdışı)`, String(d.droneId)))));
				addSelectEl.dataset.signature = signature;
				if (candidates.some((d) => String(d.droneId) === chosen)) {
					addSelectEl.value = chosen;
				}
			}
			const locked = form.busy ? BUSY : (form.discarding ? ANSWER_FIRST : null);
			const noCandidate = candidates.length > 0 ? null
				: (hooks.drones().length === 0 ? 'Henüz veri gönderen İHA yok' : "Bütün İHA'lar eklendi");
			setBlocked(addEl, locked ?? noCandidate);
			setBlocked(addSelectEl, locked ?? noCandidate);

			const reason = saveBlockReason();
			setBlocked(saveEl, locked ?? reason);
			saveReasonEl.textContent = reason ?? '';
			saveReasonEl.hidden = locked !== null || reason === null;
			setBlocked(cancelEl, locked);
			setBlocked(nameEl, form.busy ? BUSY : null);
			setBlocked(objectiveEl, form.busy ? BUSY : null);
			setBlocked(startEl, form.busy ? BUSY : null);
			const autoBlocked = syncAutoStart();
			setBlocked(autoEl, form.busy ? BUSY : autoBlocked);
			autoNoteEl.textContent = startEl.value === '' ? 'Otomatik başlatma için planlanan başlangıç zamanı girin'
				: (autoEl.checked ? "Kontroller geçince İHA'lar operatör onayı beklemeden kalkar" : '');
			autoNoteEl.hidden = autoNoteEl.textContent === '';
			discardEl.hidden = form.discarding === null;
			formErrorEl.textContent = form.error ?? '';
			formErrorEl.hidden = !form.error;
		}

		function saveBlockReason() {
			if (form.id !== null) {
				const operation = operations.get(form.id);
				const reason = operation ? blockReason('EDIT', operation) : 'Operasyon silinmiş';
				if (reason) {
					return reason;
				}
			}
			return fields().name === '' ? 'Operasyon adı boş olamaz' : null;
		}

		async function save() {
			if (form.busy || form.discarding || saveBlockReason() !== null) {
				return;
			}
			const { name, objective, start, auto } = fields();
			const body = { name, objective: objective === '' ? null : objective,
				plannedStartAt: start === '' ? null : new Date(start).toISOString(), autoStart: auto };
			form.busy = true;
			form.error = null;
			renderMembers();
			renderForm();
			try {
				if (form.id === null) {
					const created = await request('/api/operations', 'POST', body);
					form.id = created.id;
					store(created);
				} else if (fieldsChanged()) {
					store(await request(`/api/operations/${form.id}`, 'PUT', body));
				}
				form.storedFields = { name, objective, start, auto };
				// form.stored follows each step, so that saving again after an error goes on from there.
				const { remove, add } = Logic.memberChanges(form.stored, form.members);
				for (const droneId of remove) {
					await request(`/api/operations/${form.id}/drones/${droneId}`, 'DELETE');
					form.stored = form.stored.filter((d) => d.droneId !== droneId);
				}
				for (const drone of add) {
					const change = await request(`/api/operations/${form.id}/drones`, 'POST', drone);
					form.stored = [...form.stored, drone];
					store(change.operation);
				}
				const savedId = form.id;
				closeForm();
				select(savedId);
				// A removal is answered without the operation; the topic brings it, the list makes sure.
				load();
			} catch (e) {
				form.busy = false;
				form.error = e.message;
				changed();
			}
		}

		// --- Keys --------------------------------------------------------------------------------

		/** True while Esc belongs to this drawer: it ends the confirm box or the form, not the drawer. */
		function ownsEscape() {
			return Layout.current() === 'operations' && (confirm !== null || form !== null);
		}

		document.addEventListener('keydown', (event) => {
			if (event.key !== 'Escape' || !ownsEscape()) {
				return;
			}
			if (confirm) {
				cancelConfirm();
			} else if (form.discarding) {
				keepForm();
			} else {
				leaveForm(() => {});
			}
		});

		setInterval(tick, 1000);
		render();

		return {
			load,
			handleMessage,
			missionsChanged,
			ownsEscape,
			/** hooks.commandBlock() or hooks.replayedId() changed: an open question goes, the buttons follow. */
			refreshBlock: () => {
				if (!busy) {
					confirm = null;
				}
				renderDetail();
			},
			/** The drone list or the drones' link changed: refresh the form's choices. */
			refreshDrones: () => {
				if (form) {
					renderForm();
				}
			},
			/** The ACTIVE or PAUSED operation the drone is in, or null. */
			operationOf: (droneId) => Logic.runningOperationOf(droneId, [...operations.values()]),
		};
	}

	return { attach };
})();
