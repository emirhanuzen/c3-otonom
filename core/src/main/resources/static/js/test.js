'use strict';

/*
 * Simulation test page. Shown only when GET /api/sim/status says enabled;
 * otherwise the page just says that simulation mode is off.
 *
 * One row per drone with its live values (GET /api/drones, then /topic/drones) and one on/off button per
 * fault, whose state is the simulator's (simFaults, read by the edge adapter; sim-fault-logic.js); below, the
 * last 20 commands as they change on /topic/commands. Same tokens, fonts and status icons as the map
 * (map.css, ui.js).
 */
(() => {
	const Commands = window.OtonomCommands;
	const Ui = window.OtonomUi;
	const Auth = window.OtonomAuth;
	const SimFaults = window.OtonomSimFaults;
	const HISTORY_SIZE = 20;
	const RECONNECT_DELAY_MS = 2000;
	const LINK_DROP_SECONDS = [5, 15, 30];
	/** The countdown and the settling of the buttons are redrawn this often. */
	const TICK_MS = 250;
	/** Commands of a drone read on load to find a link drop still in effect. */
	const RESTORE_LIMIT = 20;
	/** Final commands kept for a POST answer that comes after its /topic/commands update. */
	const EARLY_FINALS_SIZE = 50;
	/** In FAULT_RESET's detail when the autopilot refused the battery reset (edge adapter, command_executor.py). */
	const BATTERY_RESET_NOT_SUPPORTED = 'battery reset not supported';

	const LINK_LABELS = {
		ONLINE: 'Çevrimiçi',
		STALE: 'Gecikmeli',
		LOST: 'Bağlantı kayıp',
	};
	// MAVLink GPS_FIX_TYPE.
	const FIX_LABELS = ['GPS yok', 'Fix yok', '2D', '3D', 'DGPS', 'RTK float', 'RTK fixed', 'Statik', 'PPP'];
	const CONNECTION_STATES = {
		connecting: { text: 'Sunucuya bağlanıyor…', kind: 'pending' },
		connected: { text: 'Sunucuya bağlı', kind: 'ok' },
		disconnected: { text: 'Bağlantı koptu, yeniden deneniyor…', kind: 'crit' },
	};
	/** Command status class (Commands.statusClass) -> status icon. */
	const COMMAND_KINDS = { pending: 'pending', accepted: 'ok', failed: 'crit' };

	/** Keys of entry.pending besides the toggles' simFaults keys. */
	const LINK_DROP_KEY = 'linkDrop';
	const CAPACITY_KEY = 'batteryCapacityLimited';
	const RESET_KEY = 'reset';

	const noticeEl = document.getElementById('notice');
	const connectionEl = document.querySelector('.connection');
	const fleetBody = document.getElementById('fleet-body');
	const historyBody = document.getElementById('history-body');

	/**
	 * droneId -> { row, state, controls, views, pending, linkDropUntil }.
	 * pending: key -> { want, status, acceptedAt } of the command a button sent; views: key -> the last view
	 * (sim-fault-logic.js), whose action a click sends; linkDropUntil: ms when the link drop in effect ends.
	 */
	const drones = new Map();
	/** commandId -> { row, status }; the table holds at most HISTORY_SIZE rows. */
	const history = new Map();
	/** commandId -> { droneId, key } of the commands the buttons sent, until they are final. */
	const owners = new Map();
	/** commandId -> final CommandDto not owned yet (the topic was faster than the POST answer). */
	const earlyFinals = new Map();

	// --- Start ---------------------------------------------------------------------

	Auth.fetch('/api/sim/status')
		.then((response) => {
			if (!response.ok) {
				throw new Error(`HTTP ${response.status}`);
			}
			return response.json();
		})
		.then((status) => {
			if (status.enabled) {
				start();
			} else {
				showNotice('Simülasyon modu kapalı');
			}
		})
		.catch((error) => {
			console.error('Simülasyon durumu alınamadı:', error);
			showNotice('Sunucuya ulaşılamadı');
		});

	function showNotice(text) {
		noticeEl.textContent = text;
		noticeEl.hidden = false;
		connectionEl.hidden = true;
	}

	function start() {
		document.getElementById('fleet').hidden = false;
		document.getElementById('history').hidden = false;
		renderFaultLegend();

		Auth.fetch('/api/drones')
			.then((response) => {
				if (!response.ok) {
					throw new Error(`HTTP ${response.status}`);
				}
				return response.json();
			})
			.then((states) => states.forEach(update))
			.catch((error) => console.error('İHA listesi alınamadı:', error));

		setConnection('connecting');
		const client = new StompJs.Client({
			brokerURL: `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws`,
			reconnectDelay: RECONNECT_DELAY_MS,
			beforeConnect: () => {
				client.connectHeaders = Auth.csrfHeaders();
			},
			onConnect: () => {
				setConnection('connected');
				client.subscribe('/topic/drones', (message) => JSON.parse(message.body).forEach(update));
				client.subscribe('/topic/commands', (message) => showCommand(JSON.parse(message.body)));
			},
			onWebSocketClose: () => {
				setConnection('disconnected');
				// An ended session goes to the login page.
				Auth.check();
			},
			onStompError: (frame) => {
				console.error('STOMP hatası:', frame.headers.message, frame.body);
				setConnection('disconnected');
			},
		});
		client.activate();

		// The countdown of a link drop and the buttons waiting for the adapter's new state.
		setInterval(() => drones.forEach(renderFaults), TICK_MS);
	}

	function setConnection(state) {
		const { text, kind } = CONNECTION_STATES[state];
		connectionEl.className = `connection ${state}`;
		Ui.setStatusIcon(connectionEl.querySelector('.conn-icon'), kind, text);
		connectionEl.querySelector('.text').textContent = text;
	}

	// --- Drones --------------------------------------------------------------------

	function update(state) {
		let entry = drones.get(state.droneId);
		if (!entry) {
			entry = { pending: {}, views: {}, linkDropUntil: null };
			drones.set(state.droneId, entry);
			createRow(entry, state.droneId);
			restoreLinkDrop(entry, state.droneId);
		}
		entry.state = state;

		const { row } = entry;
		const link = state.linkStatus;
		row.className = `status-${link.toLowerCase()}`;
		Ui.setStatusIcon(row.querySelector('.link-icon'), Ui.LINK_KINDS[link], LINK_LABELS[link] ?? link);
		row.querySelector('.link-text').textContent = link === 'ONLINE'
			? LINK_LABELS[link] : `${LINK_LABELS[link] ?? link} · ${Math.round(state.ageMs / 1000)} sn`;
		row.querySelector('.battery').innerHTML = state.battery?.percent == null ? Ui.numHtml(null)
			: `<span class="num">%${state.battery.percent}</span>`;
		row.querySelector('.gps').innerHTML = gpsHtml(state.gps);
		row.querySelector('.alt').innerHTML = Ui.numHtml(state.position?.altRel, 0, 'm');
		row.querySelector('.mode').textContent = state.status?.mode ?? '—';
		renderFaults(entry);
	}

	function createRow(entry, droneId) {
		const row = document.createElement('tr');
		row.dataset.droneId = droneId;
		row.innerHTML = `
			<th scope="row">${label(droneId)}</th>
			<td><span class="link-cell"><span class="link-icon"></span><span class="link-text"></span></span></td>
			<td class="num battery"></td>
			<td class="gps"></td>
			<td class="num alt"></td>
			<td class="mode"></td>
			<td class="faults"><div class="fault-buttons"></div></td>`;

		const buttons = row.querySelector('.fault-buttons');
		const controls = {};
		SimFaults.TOGGLES.forEach((toggle) => {
			controls[toggle.key] = faultButton(entry, droneId, toggle.key);
			buttons.append(controls[toggle.key]);
		});

		const linkDrop = document.createElement('span');
		linkDrop.className = 'link-drop';
		controls[LINK_DROP_KEY] = faultButton(entry, droneId, LINK_DROP_KEY);
		const select = document.createElement('select');
		select.setAttribute('aria-label', `${label(droneId)} bağlantı kesme süresi`);
		select.innerHTML = LINK_DROP_SECONDS.map((s) => `<option value="${s}">${s} sn</option>`).join('');
		select.addEventListener('change', () => renderFaults(entry));
		controls.linkDropSeconds = select;
		linkDrop.append(controls[LINK_DROP_KEY], select);
		buttons.append(linkDrop);

		// Secondary and apart: it turns everything off and refills the battery.
		const reset = document.createElement('button');
		reset.type = 'button';
		reset.className = 'reset';
		reset.textContent = Ui.upper(SimFaults.RESET_LABEL);
		reset.addEventListener('click', () => send(entry, droneId, RESET_KEY, { type: 'FAULT_RESET' },
			SimFaults.RESET_LABEL, null));
		controls[RESET_KEY] = reset;
		buttons.append(reset);

		// The capacity fault has no button: a warning with a "düzelt" link while the pack is limited.
		const warning = document.createElement('div');
		warning.className = 'capacity-warning';
		warning.hidden = true;
		warning.innerHTML = `${Ui.statusIcon('warn')}<span class="text"></span> · `
			+ '<button type="button" class="text-link">düzelt</button>';
		warning.querySelector('.text-link').addEventListener('click', () => {
			const action = entry.views[CAPACITY_KEY]?.action;
			if (action) {
				send(entry, droneId, CAPACITY_KEY, action, 'Batarya kapasitesini düzelt', false);
			}
		});
		controls.capacityWarning = warning;
		row.querySelector('.faults').append(warning);

		entry.row = row;
		entry.controls = controls;
		fleetBody.querySelector('.empty')?.remove();
		const next = [...fleetBody.children].find((tr) => Number(tr.dataset.droneId) > droneId);
		fleetBody.insertBefore(row, next ?? null);
	}

	/** A toggle or the link drop button; a click sends the action of its last view. */
	function faultButton(entry, droneId, key) {
		const button = document.createElement('button');
		button.type = 'button';
		button.className = 'ghost fault-toggle';
		button.addEventListener('click', () => {
			const view = entry.views[key];
			if (!view?.action) {
				return;
			}
			const want = key === LINK_DROP_KEY ? null : !view.on;
			send(entry, droneId, key, view.action, Commands.typeLabel(view.action), want);
		});
		return button;
	}

	/** The fault buttons of a drone from its simFaults, its link and the commands on their way. */
	function renderFaults(entry) {
		if (!entry.state) {
			return;
		}
		const now = Date.now();
		const link = entry.state.linkStatus;
		const simFaults = entry.state.simFaults;
		settlePending(entry, simFaults, now);
		if (entry.linkDropUntil != null && entry.linkDropUntil <= now) {
			entry.linkDropUntil = null;
		}

		SimFaults.TOGGLES.forEach((toggle) => {
			const view = SimFaults.toggleView(toggle, simFaults, { link, pending: entry.pending[toggle.key] });
			showButton(entry.controls[toggle.key], view, Ui.upper(view.text));
			entry.views[toggle.key] = view;
		});

		const select = entry.controls.linkDropSeconds;
		const drop = SimFaults.linkDropView(simFaults, { until: entry.linkDropUntil, now, link,
			pending: entry.pending[LINK_DROP_KEY], seconds: Number(select.value) });
		showButton(entry.controls[LINK_DROP_KEY], drop,
			Ui.upper(drop.text) + (drop.countdown ? ` · ${drop.countdown}` : ''));
		entry.views[LINK_DROP_KEY] = drop;
		select.disabled = drop.on || drop.sending || link !== 'ONLINE' || simFaults == null;
		select.title = !select.disabled ? 'Bağlantının kesileceği süre'
			: (drop.on ? 'Bağlantı kesik; süre bitince ya da düğmeye basınca seçilebilir' : drop.title);

		const reset = entry.controls[RESET_KEY];
		reset.disabled = link !== 'ONLINE' || entry.pending[RESET_KEY] != null;
		reset.title = entry.pending[RESET_KEY] ? 'Komut uygulanıyor'
			: (link !== 'ONLINE' ? SimFaults.NOT_ONLINE_TITLE
				: 'Bütün arızaları kapatır, bağlantı kesmeyi bitirir ve bataryayı %100\'e doldurur');

		const warning = entry.controls.capacityWarning;
		const capacity = SimFaults.capacityWarning(simFaults, { link, pending: entry.pending[CAPACITY_KEY] });
		warning.hidden = capacity == null;
		if (capacity) {
			warning.querySelector('.text').textContent = capacity.text;
			const fix = warning.querySelector('.text-link');
			fix.disabled = capacity.action == null;
			fix.title = capacity.title;
			fix.textContent = capacity.sending ? 'düzeltiliyor…' : 'düzelt';
		}
		entry.views[CAPACITY_KEY] = capacity;
	}

	function showButton(button, view, text) {
		if (button.textContent !== text) {
			button.textContent = text;
		}
		button.disabled = view.disabled;
		button.title = view.title ?? '';
		button.classList.toggle('on', view.on && !view.sending);
		button.setAttribute('aria-pressed', String(view.on));
	}

	/** Lets go of the commands that no longer hold their button (sim-fault-logic.js settled). */
	function settlePending(entry, simFaults, now) {
		Object.entries(entry.pending).forEach(([key, pending]) => {
			const done = pending.want == null ? pending.status != null && pending.status !== 'PENDING'
				: SimFaults.settled(pending, simFaults, key, now);
			if (done) {
				delete entry.pending[key];
			}
		});
	}

	async function send(entry, droneId, key, action, text, want) {
		entry.pending[key] = { want, status: 'PENDING', acceptedAt: null };
		renderFaults(entry);
		try {
			const command = await Commands.send(droneId, action.type, action.params ?? {});
			owners.set(command.id, { droneId, key });
			showCommand(earlyFinals.get(command.id) ?? command);
			earlyFinals.delete(command.id);
		} catch (error) {
			delete entry.pending[key];
			showLocalError(droneId, text, error.message);
		}
		renderFaults(entry);
	}

	/** A command update for the buttons: the pending state of its button and the link drop's countdown. */
	function trackCommand(command) {
		if (!Commands.isFinal(command.status)) {
			return;
		}
		const entry = drones.get(command.droneId);
		const owner = owners.get(command.id);
		if (owner) {
			owners.delete(command.id);
			const pending = drones.get(owner.droneId)?.pending[owner.key];
			if (pending && pending.status === 'PENDING') {
				pending.status = command.status;
				pending.acceptedAt = Date.now();
			}
		} else {
			earlyFinals.set(command.id, command);
			while (earlyFinals.size > EARLY_FINALS_SIZE) {
				earlyFinals.delete(earlyFinals.keys().next().value);
			}
		}
		if (entry && command.status === 'ACCEPTED') {
			if (command.type === 'FAULT_LINK_DROP' && command.params?.seconds != null) {
				entry.linkDropUntil = Date.now() + command.params.seconds * 1000;
			} else if (command.type === 'FAULT_LINK_DROP_OFF' || command.type === 'FAULT_RESET') {
				entry.linkDropUntil = null;
			}
		}
		if (entry) {
			renderFaults(entry);
		}
	}

	/** A link drop accepted before the page was (re)loaded is still counted down. */
	function restoreLinkDrop(entry, droneId) {
		Auth.fetch(`/api/drones/${droneId}/commands?limit=${RESTORE_LIMIT}`)
			.then((response) => {
				if (!response.ok) {
					throw new Error(`HTTP ${response.status}`);
				}
				return response.json();
			})
			.then((commands) => {
				const until = SimFaults.linkDropUntil(commands);
				// A command seen live meanwhile is newer than this list.
				if (entry.linkDropUntil == null && until != null && until > Date.now()) {
					entry.linkDropUntil = until;
					renderFaults(entry);
				}
			})
			.catch((error) => console.error('İHA komutları alınamadı:', error));
	}

	// --- Command history -------------------------------------------------------------

	/** A CommandDto from /topic/commands or from a POST answer. */
	function showCommand(command) {
		let item = history.get(command.id);
		if (item && Commands.isFinal(item.status) && !Commands.isFinal(command.status)) {
			return; // a late PENDING
		}
		if (!item) {
			item = { row: document.createElement('tr') };
			history.set(command.id, item);
			prepend(item.row);
		}
		item.status = command.status;
		// The adapter's FAULT_RESET says so when the autopilot refused MAV_CMD_BATTERY_RESET.
		if (command.type === 'FAULT_RESET' && command.status === 'ACCEPTED') {
			document.getElementById('battery-note').hidden = !command.detail?.includes(BATTERY_RESET_NOT_SUPPORTED);
		}
		fillHistoryRow(item.row, command.issuedAt, command.droneId, Commands.typeLabel(command),
			Commands.statusClass(command.status), Commands.statusLabel(command.status),
			[Commands.detailText(command), command.note].filter(Boolean).join(' · '));
		trackCommand(command);
	}

	/** A command the core refused (400/403/404/409) never gets an id; it is listed once. */
	function showLocalError(droneId, text, detail) {
		const row = document.createElement('tr');
		prepend(row);
		fillHistoryRow(row, new Date().toISOString(), droneId, text, 'failed', 'Gönderilemedi', detail);
	}

	function prepend(row) {
		historyBody.querySelector('.empty')?.remove();
		historyBody.prepend(row);
		while (historyBody.children.length > HISTORY_SIZE) {
			const last = historyBody.lastElementChild;
			for (const [id, item] of history) {
				if (item.row === last) {
					history.delete(id);
				}
			}
			last.remove();
		}
	}

	function fillHistoryRow(row, time, droneId, commandText, cls, statusText, detail) {
		row.className = `command-${cls}`;
		row.innerHTML = '<td class="time num"></td><td></td><td></td>'
			+ `<td><span class="status-badge">${Ui.statusIcon(COMMAND_KINDS[cls] ?? 'off')}<span></span></span></td>`
			+ '<td class="detail"></td>';
		const cells = row.children;
		cells[0].textContent = formatTime(time);
		cells[1].textContent = label(droneId);
		cells[2].textContent = commandText;
		cells[3].querySelector('.status-badge > span').textContent = statusText;
		cells[4].textContent = detail ?? '';
	}

	// --- Fault legend ------------------------------------------------------------------

	/** What each fault does, whether it lasts and how it goes off; once for the whole table. */
	function renderFaultLegend() {
		const legend = document.getElementById('fault-legend');
		const entries = [...SimFaults.FAULTS.map((fault) => [fault.label(null), fault.description]),
			['Bağlantı kesme', SimFaults.LINK_DROP_DESCRIPTION]];
		legend.innerHTML = entries.map(([term, text]) => `<div><dt>${Ui.escapeHtml(term)}</dt>`
			+ `<dd>${Ui.escapeHtml(text)}</dd></div>`).join('');
	}

	// --- Helpers -------------------------------------------------------------------

	function label(droneId) {
		return `IHA-${droneId}`;
	}

	function gpsHtml(gps) {
		if (gps?.fixType == null && gps?.satellites == null) {
			return Ui.numHtml(null);
		}
		const fix = gps.fixType == null ? '—' : (FIX_LABELS[gps.fixType] ?? String(gps.fixType));
		const satellites = gps.satellites == null ? '—' : gps.satellites;
		return `${Ui.escapeHtml(fix)} / <span class="num">${satellites}</span>`;
	}

	function formatTime(iso) {
		const date = new Date(iso);
		return Number.isNaN(date.getTime()) ? '' : date.toLocaleTimeString('tr-TR');
	}
})();
