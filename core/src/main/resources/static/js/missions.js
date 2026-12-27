'use strict';

/*
 * Missions on the live map, used by map.js through
 * window.OtonomMissions.attach(map, sectionEl, hooks).
 *
 * The "Görevler" drawer lists the stored missions (GET /api/missions, /topic/missions). Choosing
 * one only draws it in the editor: the map keeps its position and zoom; the row's target button
 * ("Göreve git") fits the map to the mission. Under each mission, every drone it is assigned to
 * shows its progress ("IHA-2 · 4/12 · %37" and a thin bar), from the core's missionProgress
 * (by distance), missionLap and missionPhase of the live drone state ("1. noktaya gidiyor · 2,4 km"
 * before the first waypoint, "Tamamlandı", "Durduruldu").
 * Choosing a mission, "Yeni görev" or "İçe aktar" (a .waypoints file) opens the editor:
 * a map click adds a waypoint, a numbered marker is dragged to move it and clicked to change
 * its altitude or delete it. Every change is checked with POST /api/missions/validate: blocked
 * legs are red, clear legs violet (--accent) and dashed, waypoints inside a zone get a red ring.
 * Turns sharper than otonom.mission.sharp-turn-deg come back as validation warnings: listed under the
 * summary, their waypoints get an orange ring. With "Köşe yumuşatma" on, "Otomatik düzelt" also adds
 * two points after each sharp corner (smoothCorners=true).
 * The altitudes are "yerden" (above the ground) or "kalkışa göre" (above home), as
 * GET /api/missions/settings (otonom.mission.altitude-frame) says; with TERRAIN, a chosen drone whose
 * terrainStatus is not OK gets "kalkışa göre, arazi verisi yok", as the core falls back for it.
 * "Otomatik düzelt" shows the detours of POST /api/missions/autofix and saves them once
 * confirmed; "İHA'ya ata" sends the stored mission to the chosen drone
 * (POST /api/missions/{id}/assign) after a confirmation inside the panel.
 * "Görevi taşı" lets a drag on the map move the whole mission (one offset for every waypoint,
 * altitudes kept); "Seçili İHA'nın yanına taşı" puts its centroid 1 km north of the selected
 * drone. Both only change the draft, which is validated again and stored with "Kaydet".
 * "Görevi başlat" (in the editor and on every listed mission) starts a stored mission on a drone
 * with POST /api/missions/{id}/launch: the core takes off first when the drone is on the ground.
 * Its steps arrive on /topic/missions and show in a toast and in the drone's popup.
 *
 * The mission assigned to each drone is drawn as a thin line in the drone's color, and
 * progress(state) gives the mission line of the selected drone's card.
 */
window.OtonomMissions = (() => {
	const Logic = window.OtonomMissionLogic;
	const Ui = window.OtonomUi;
	const DEFAULT_ALT_M = 100;
	const MIN_ALT_M = 30;
	const MAX_ALT_M = 500;
	const MAX_WAYPOINTS = 100;
	const NAME_MAX_LENGTH = 100;
	const VALIDATE_DELAY_MS = 300;
	/** Leg colors of the editor, as color tokens: blocked red, clear --accent, unchecked gray (green is kept
	 * for status dots, DESIGN.md 2); the autofix preview orange. */
	const BLOCKED_COLOR = '--crit';
	const CLEAR_COLOR = '--accent';
	const PENDING_COLOR = '--text-3';
	const PREVIEW_COLOR = '--warn';
	/** TAKEOFF limits of the core (CommandValidator), for the launch question. */
	const TAKEOFF_MIN_ALT_M = 30;
	const TAKEOFF_MAX_ALT_M = 300;
	/** Launch steps (MissionLaunchStatus) as the operator reads them. */
	const LAUNCH_LABELS = {
		VALIDATING: 'Doğrulanıyor...',
		TAKING_OFF: 'Kalkıyor...',
		UPLOADING: 'Görev yükleniyor...',
		RUNNING: 'Görev başladı',
		FAILED: 'Başlatılamadı',
	};
	const ACTIVE_LAUNCH = new Set(['VALIDATING', 'TAKING_OFF', 'UPLOADING']);
	/** A failed launch stays in the drone's popup this long. */
	const FAILED_LAUNCH_POPUP_MS = 2 * 60 * 1000;

	function launchLabel(status) {
		return LAUNCH_LABELS[status] ?? status;
	}

	/** A refused request, with the ProblemDetail's detail as the message and the body as `problem`. */
	async function request(url, options) {
		let response;
		try {
			response = await window.OtonomAuth.fetch(url, options);
		} catch {
			throw new Error('Sunucuya ulaşılamadı');
		}
		if (response.status === 204) {
			return null;
		}
		let body = null;
		try {
			body = await response.json();
		} catch {
			// No JSON body; the HTTP status says enough.
		}
		if (!response.ok) {
			const error = new Error(body?.detail ?? `HTTP ${response.status}`);
			error.problem = body;
			error.status = response.status;
			throw error;
		}
		return body;
	}

	function postJson(url, body) {
		return request(url, {
			method: 'POST',
			headers: { 'Content-Type': 'application/json' },
			body: JSON.stringify(body),
		});
	}

	/** The collision warning's texts (conflict-logic.js, loaded after this file: looked up when used). */
	function Conflict() {
		return window.OtonomConflict;
	}

	/** The body with altOffsetM when there is one (an older core ignores an unknown field anyway). */
	function withOffset(body, altOffsetM) {
		return altOffsetM ? { ...body, altOffsetM } : body;
	}

	/**
	 * The check before a command for this stored mission flown by this drone (POST /api/missions/{id}/validate with
	 * droneId): its CommandConflictDto list; [] when it cannot be had, so a failed check never holds a command up.
	 */
	async function missionConflicts(missionId, droneId) {
		if (missionId == null || droneId == null) {
			return [];
		}
		try {
			const validation = await request(`/api/missions/${missionId}/validate?droneId=${droneId}`, { method: 'POST' });
			return validation?.conflicts ?? [];
		} catch {
			return [];
		}
	}

	/** One line per conflict, then the note when the raise does not clear all of them. */
	function conflictLines(conflicts) {
		const lines = Conflict().commandWarnings(conflicts);
		const note = Conflict().raiseNote(conflicts, (droneId) => `IHA-${droneId}`);
		return [...lines, ...(note ? [note] : [])].map((line) => {
			const div = document.createElement('div');
			div.textContent = line;
			return div;
		});
	}

	function round7(value) {
		return Math.round(value * 1e7) / 1e7;
	}

	/**
	 * The parts of a progress line: "4/12", "Tur 2" (looped missions only) and "%37". null parts are left out.
	 * Outside the mission's legs one text stands instead (Logic.progressPhaseText): "1. noktaya gidiyor ·
	 * 2,4 km" before the first waypoint, "Tamamlandı", "Durduruldu".
	 * progress: { seq, count, lap, fraction, phase, toFirstM } of progress().
	 */
	function progressParts(progress) {
		const phaseText = Logic.progressPhaseText(progress);
		if (phaseText !== null && progress.phase === 'APPROACH') {
			const parts = ['<span class="mission-phase">1. noktaya gidiyor</span>'];
			if (progress.toFirstM != null) {
				const { value, unit } = Logic.distanceParts(progress.toFirstM);
				parts.push(`<span title="İHA'nın görevin 1. noktasına uzaklığı"><span class="num">${value}</span>`
					+ `<span class="unit">${unit}</span></span>`);
			}
			return parts;
		}
		if (phaseText !== null) {
			return [`<span class="mission-phase">${phaseText}</span>`];
		}
		return [
			progress.seq != null ? `<span class="num">${progress.seq}/${progress.count}</span>`
				: `<span class="num">–/${progress.count}</span>`,
			progress.lap != null ? `<span>Tur <span class="num">${progress.lap}</span></span>` : null,
			progress.fraction != null ? `<span class="num">%${Math.round(progress.fraction * 100)}</span>` : null,
		].filter(Boolean);
	}

	/** "1 → 2: Kışla, Orduevi"; the drone's leg is "İHA → 1". */
	function legText(leg) {
		const from = leg.from == null ? 'İHA' : String(leg.from + 1);
		return `${from} → ${leg.to + 1}: ${leg.zones.join(', ')}`;
	}

	/**
	 * hooks.isMapBusy(): true while another tool owns map clicks (GOTO target, zone drawing).
	 * hooks.onEditStart(): called when the editor opens, so map.js can cancel those tools and fold
	 * the other panel sections; hooks.onEditEnd(): called when it closes.
	 * hooks.drones(): [{ droneId, label, online, onGround, flightPhase, missionOutdated }] for the assign and launch
	 * lists; onGround and flightPhase come from the core's flightPhase (FlightPhaseResolver).
	 * hooks.droneColor(id), hooks.droneLabel(id), hooks.dronePosition(id) (L.LatLng or null).
	 * hooks.onCommand(command): the CommandDto of an assignment, for map.js's toasts.
	 * hooks.selectedDroneId(): the drone selected on the map, or null ("Seçili İHA'nın yanına taşı").
	 * hooks.onLaunch(launch): every step of a mission launch (MissionLaunchDto), for map.js's toasts.
	 * hooks.droneState(id): the drone's live state (DroneStateResponseDto) or null, for the progress lines.
	 * hooks.commandBlock(): why no command can be given to any drone now (a flight replay is open), or null; after it
	 * changed map.js calls refreshBlock().
	 * hooks.editBlock(): why no mission can be opened in the editor now, or null; refreshBlock() too.
	 * hooks.is3d(): the 3D view is open; hooks.pointBlock(): why no waypoint can be added in it, or null.
	 * hooks.focusPlaces(corners): shows the box of these { lat, lon } in the 3D view; false when that is not open.
	 * hooks.onMissions(): after the list of missions (list()) changed.
	 * hooks.obscuredRightPx(), hooks.obscuredLeftPx(): how much of the map's right and left edges the
	 * panels over it cover, kept free when fitting.
	 */
	function attach(map, sectionEl, hooks) {
		const editLayer = L.layerGroup().addTo(map);
		const previewLayer = L.layerGroup().addTo(map);
		const assignedLayer = L.layerGroup().addTo(map);

		let missions = [];
		/** droneId -> MissionAssignmentDto */
		let assignments = new Map();
		/**
		 * The open editor: { id, name, loop, waypoints: [{lat, lon, alt}], dirty, validation,
		 * validationVersion, droneLeg, confirm, busy, error, info }, or null.
		 */
		let editor = null;
		let version = 0;
		let validateTimer = null;
		let markers = [];
		let doubleClickZoomWasOn = true;
		/** Increased by every list from STOMP; a GET started before one is outdated. */
		let listVersion = 0;
		/** droneId -> the drone's latest MissionLaunchDto. */
		let launches = new Map();
		/** The launch row open under a listed mission: { missionId, droneId, confirming, busy, error, fixable }. */
		let listLaunch = null;

		sectionEl.innerHTML = `
			<ul class="mission-list"><li class="empty">Kayıtlı görev yok</li></ul>
			<p class="pane-hint">Satıra tıklamak görevi çizer, harita yerinde kalır; hedef ikonu haritayı göreve götürür.</p>
			<div class="mission-actions">
				<button type="button" class="mission-new primary">YENİ GÖREV</button>
				<button type="button" class="mission-import" title="Bir .waypoints dosyasından görev yükler">İÇE AKTAR</button>
				<input type="file" class="mission-file" accept=".waypoints,.txt" hidden>
			</div>
			<div class="mission-editor" hidden>
				<input type="text" class="mission-name" placeholder="Görev adı" maxlength="${NAME_MAX_LENGTH}">
				<label class="control-row switch">
					<span>Döngü</span>
					<input type="checkbox" class="mission-loop" role="switch">
					<span class="switch-track" aria-hidden="true"></span>
				</label>
				<div class="mission-summary"></div>
				<ul class="mission-warnings" hidden></ul>
				<div class="mission-hint"></div>
				<div class="mission-move-buttons">
					<button type="button" class="mission-move">GÖREVİ TAŞI</button>
					<button type="button" class="mission-to-drone">SEÇİLİ İHA'NIN YANINA TAŞI</button>
				</div>
				<label class="control-row switch" title="Otomatik düzelt, keskin köşelere dönüş yarıçapına göre iki ara nokta da ekler">
					<span>Köşe yumuşatma</span>
					<input type="checkbox" class="mission-smooth" role="switch">
					<span class="switch-track" aria-hidden="true"></span>
				</label>
				<div class="mission-buttons">
					<button type="button" class="mission-autofix">OTOMATİK DÜZELT</button>
					<button type="button" class="mission-save">KAYDET</button>
					<button type="button" class="mission-delete ghost">SİL</button>
					<button type="button" class="mission-close ghost">KAPAT</button>
				</div>
				<div class="mission-reason mission-save-reason" hidden></div>
				<div class="mission-assign">
					<select class="mission-drone" aria-label="Görevin atanacağı İHA"></select>
					<button type="button" class="mission-assign-button">İHA'YA ATA</button>
					<button type="button" class="mission-launch-button">GÖREVİ BAŞLAT</button>
				</div>
				<div class="mission-reason mission-assign-reason" hidden></div>
				<div class="mission-confirm" hidden>
					<div class="text"></div>
					<div class="conflict-warnings" hidden></div>
					<div class="confirm-actions">
						<button type="button" class="confirm-yes"></button>
						<button type="button" class="confirm-raise" hidden></button>
						<button type="button" class="confirm-no ghost">VAZGEÇ</button>
					</div>
				</div>
				<div class="mission-error" hidden></div>
				<div class="mission-info" hidden></div>
			</div>`;
		const listEl = sectionEl.querySelector('.mission-list');
		const fileEl = sectionEl.querySelector('.mission-file');
		const editorEl = sectionEl.querySelector('.mission-editor');
		const nameEl = sectionEl.querySelector('.mission-name');
		const loopEl = sectionEl.querySelector('.mission-loop');
		const summaryEl = sectionEl.querySelector('.mission-summary');
		const warningsEl = sectionEl.querySelector('.mission-warnings');
		const smoothEl = sectionEl.querySelector('.mission-smooth');
		smoothEl.addEventListener('change', () => renderPanel());
		/** GET /api/missions/settings; until it arrives the altitudes are labeled as above home. */
		let settings = { altitudeFrame: 'RELATIVE' };
		request('/api/missions/settings').then((loaded) => {
			if (loaded) {
				settings = loaded;
				renderPanel();
			}
		}).catch((error) => console.error('Görev ayarları alınamadı:', error));
		/** What the waypoint altitudes are measured from, for the drone chosen in the editor. */
		const altitudeReference = () => {
			const droneId = Number(droneEl.value);
			const state = droneId ? hooks.droneState(droneId) : null;
			return Logic.altitudeLabel(settings.altitudeFrame, state);
		};
		const autofixEl = sectionEl.querySelector('.mission-autofix');
		const saveEl = sectionEl.querySelector('.mission-save');
		const deleteEl = sectionEl.querySelector('.mission-delete');
		const hintEl = sectionEl.querySelector('.mission-hint');
		const moveEl = sectionEl.querySelector('.mission-move');
		const toDroneEl = sectionEl.querySelector('.mission-to-drone');
		const droneEl = sectionEl.querySelector('.mission-drone');
		const assignEl = sectionEl.querySelector('.mission-assign-button');
		const launchEl = sectionEl.querySelector('.mission-launch-button');
		const saveReasonEl = sectionEl.querySelector('.mission-save-reason');
		const assignReasonEl = sectionEl.querySelector('.mission-assign-reason');
		const confirmEl = sectionEl.querySelector('.mission-confirm');
		const confirmTextEl = confirmEl.querySelector('.text');
		const confirmYesEl = confirmEl.querySelector('.confirm-yes');
		const confirmWarningsEl = confirmEl.querySelector('.conflict-warnings');
		const confirmRaiseEl = confirmEl.querySelector('.confirm-raise');
		const errorEl = sectionEl.querySelector('.mission-error');
		const infoEl = sectionEl.querySelector('.mission-info');

		const newEl = sectionEl.querySelector('.mission-new');
		const importEl = sectionEl.querySelector('.mission-import');
		const importTitle = importEl.title;
		newEl.addEventListener('click', () => guardDirty(() => openEditor(null)));
		importEl.addEventListener('click', () => guardDirty(() => fileEl.click()));
		fileEl.addEventListener('change', () => importFile(fileEl.files[0]));
		sectionEl.querySelector('.mission-close').addEventListener('click', () => guardDirty(closeEditor));
		nameEl.addEventListener('input', () => {
			editor.name = nameEl.value;
			editor.dirty = true;
			renderPanel();
		});
		loopEl.addEventListener('change', () => {
			editor.loop = loopEl.checked;
			changed();
		});
		autofixEl.addEventListener('click', autofix);
		saveEl.addEventListener('click', () => save());
		deleteEl.addEventListener('click', () => askConfirm(`"${editor.name}" görevi silinsin mi?`, 'Görevi sil',
			deleteMission));
		moveEl.addEventListener('click', () => (editor?.moving ? stopMoving() : startMoving()));
		toDroneEl.addEventListener('click', moveNearSelectedDrone);
		droneEl.addEventListener('change', renderPanel);
		assignEl.addEventListener('click', askAssign);
		launchEl.addEventListener('click', askLaunch);
		confirmYesEl.addEventListener('click', () => editor?.confirm?.onYes());
		confirmRaiseEl.addEventListener('click', () => editor?.confirm?.onRaise?.());
		const confirmNoEl = confirmEl.querySelector('.confirm-no');
		confirmNoEl.addEventListener('click', cancelConfirm);

		// --- Missions and assignments --------------------------------------------------

		function load() {
			const current = listVersion;
			const launchList = request('/api/missions/launches').catch(() => null);
			return Promise.all([request('/api/missions'), request('/api/missions/assignments'), launchList])
				.then(([list, assigned, launched]) => {
					if (launched) {
						launches = new Map(launched.map((launch) => [launch.droneId, launch]));
					}
					if (current === listVersion) {
						setLists(list, assigned);
					}
				})
				.catch((error) => console.error('Görevler alınamadı:', error));
		}

		/** A message of /topic/missions: a MissionsChangedDto, or a launch step ({ launch }). */
		function setChanged(message) {
			if (message.launch) {
				handleLaunch(message.launch);
				return;
			}
			listVersion++;
			setLists(message.missions, message.assignments);
		}

		/** One step of a launch: kept for the popup, shown as a toast. */
		function handleLaunch(launch) {
			const known = launches.get(launch.droneId);
			// Steps of one launch may cross (POST answer and STOMP): never go back in time.
			if (known && known.startedAt === launch.startedAt && Date.parse(known.updatedAt) > Date.parse(launch.updatedAt)) {
				return;
			}
			if (known && known.startedAt === launch.startedAt && known.status === launch.status
				&& known.updatedAt === launch.updatedAt) {
				return;
			}
			launches.set(launch.droneId, launch);
			hooks.onLaunch(launch);
			renderList();
			if (editor) {
				renderPanel();
			}
		}

		function isLaunching(droneId) {
			return ACTIVE_LAUNCH.has(launches.get(droneId)?.status);
		}

		function setLists(list, assigned) {
			missions = list ?? [];
			assignments = new Map((assigned ?? []).map((a) => [a.droneId, a]));
			renderList();
			renderAssigned();
			hooks.onMissions();
		}

		function renderList() {
			const editBlock = hooks.editBlock();
			newEl.disabled = editBlock !== null;
			newEl.title = editBlock ?? '';
			importEl.disabled = editBlock !== null;
			importEl.title = editBlock ?? importTitle;
			if (missions.length === 0) {
				listEl.innerHTML = '<li class="empty">Kayıtlı görev yok</li>';
				updatePrimary();
				return;
			}
			listEl.replaceChildren(...missions.flatMap((mission) => {
				const item = document.createElement('li');
				item.classList.toggle('selected', editor?.id === mission.id);
				item.title = editBlock ?? 'Görevi çiz ve düzenle (harita yerinde kalır)';
				const name = document.createElement('span');
				name.className = 'name';
				name.textContent = mission.name;
				const meta = document.createElement('span');
				meta.className = 'meta';
				meta.textContent = `${mission.waypoints.length} nokta${mission.loop ? ' · döngü' : ''}`;
				item.append(name, meta);
				const goButton = document.createElement('button');
				goButton.type = 'button';
				goButton.className = 'row-icon';
				goButton.title = 'Göreve git';
				goButton.setAttribute('aria-label', `${mission.name}: göreve git`);
				goButton.innerHTML = '<svg class="icon" aria-hidden="true"><use href="#i-focus"/></svg>';
				goButton.addEventListener('click', (event) => {
					event.stopPropagation();
					focusMission(mission);
				});
				const launchButton = document.createElement('button');
				launchButton.type = 'button';
				launchButton.className = 'mission-item-launch';
				launchButton.textContent = 'BAŞLAT';
				launchButton.disabled = editBlock !== null;
				launchButton.title = editBlock ?? 'Görevi başlat';
				launchButton.addEventListener('click', (event) => {
					event.stopPropagation();
					openListLaunch(mission);
				});
				item.append(launchButton, goButton);
				[...assignments.values()].filter((a) => a.missionId === mission.id).forEach((a) => {
					item.append(progressRow(a.droneId));
				});
				item.addEventListener('click', () => {
					if (editor?.id !== mission.id && hooks.editBlock() === null) {
						guardDirty(() => openEditor(mission));
					}
				});
				return listLaunch?.missionId === mission.id ? [item, listLaunchRow(mission)] : [item];
			}));
			updateProgress();
			updatePrimary();
		}

		/**
		 * DESIGN.md 1.8: the drawer has one filled button. It is the step the operator is at: the open question,
		 * the launch row, the editor ("Kaydet" while there is something to save, then "Görevi başlat"), and
		 * "Yeni görev" when nothing is open.
		 */
		function updatePrimary() {
			const launchRowEl = listEl.querySelector('.mission-launch-row :is(.confirm-yes, .launch-start)');
			let primary = newEl;
			if (editor?.confirm) {
				primary = confirmYesEl;
			} else if (launchRowEl) {
				primary = launchRowEl;
			} else if (editor) {
				primary = saveEl.disabled ? launchEl : saveEl;
			}
			[newEl, confirmYesEl, saveEl, launchEl, launchRowEl].forEach((button) => {
				button?.classList.toggle('primary', button === primary);
			});
		}

		/** One progress line under a listed mission, filled by updateProgress(). */
		function progressRow(droneId) {
			const row = document.createElement('div');
			row.className = 'mission-progress';
			row.dataset.droneId = droneId;
			row.innerHTML = '<span class="swatch"></span><span class="text"></span>'
				+ '<span class="meter progress-meter"><span class="meter-fill"></span></span>';
			row.querySelector('.swatch').style.background = hooks.droneColor(droneId);
			return row;
		}

		/**
		 * Refreshes the listed missions' progress lines in place, and the assigned missions' legs when a
		 * drone reached another one; called by map.js on every drone update.
		 */
		function updateProgress() {
			refreshAssigned();
			listEl.querySelectorAll('.mission-progress').forEach((row) => {
				const droneId = Number(row.dataset.droneId);
				const state = hooks.droneState(droneId) ?? { droneId };
				const info = progress(state);
				const parts = info ? (info.launch ? [Ui.escapeHtml(info.launch)] : progressParts(info)) : [];
				// The drone flies a version of the mission from before its last edit.
				if (assignments.get(droneId)?.outdated) {
					parts.push('eski sürüm');
				}
				const html = [Ui.escapeHtml(hooks.droneLabel(droneId)), ...parts].join(' · ');
				const text = row.querySelector('.text');
				if (text.innerHTML !== html) {
					text.innerHTML = html;
				}
				const meter = row.querySelector('.meter');
				meter.hidden = info?.fraction == null;
				meter.firstElementChild.style.width = `${Math.round((info?.fraction ?? 0) * 100)}%`;
				row.classList.toggle('is-stale', state.linkStatus != null && state.linkStatus !== 'ONLINE');
			});
		}

		/** "Göreve git": fits the map to the mission, clear of the drawer. */
		function focusMission(mission) {
			fitWaypoints(mission.waypoints);
		}

		// --- "Başlat" on a listed mission ----------------------------------------------------

		function openListLaunch(mission) {
			const drones = hooks.drones();
			const selected = hooks.selectedDroneId();
			const droneId = drones.some((d) => d.droneId === selected) ? selected
				: (drones.find((d) => d.online) ?? drones[0])?.droneId ?? null;
			listLaunch = listLaunch?.missionId === mission.id
				? null
				: { missionId: mission.id, droneId, confirming: false, busy: false, error: null, fixable: false };
			renderList();
		}

		function listLaunchRow(mission) {
			const state = listLaunch;
			const row = document.createElement('li');
			row.className = 'mission-launch-row';
			const select = droneSelect(state.droneId);
			select.addEventListener('change', () => {
				state.droneId = Number(select.value) || null;
				state.error = null;
				renderList();
			});
			const text = document.createElement('div');
			text.className = 'mission-launch-text';
			const actions = document.createElement('div');
			actions.className = 'mission-launch-actions';
			const blockReason = hooks.commandBlock() ?? (state.droneId == null ? 'İHA seçin'
				: (isLaunching(state.droneId) ? 'Bu İHA için başlatma sürüyor' : null));
			if (state.confirming) {
				text.textContent = launchQuestion(mission, state.droneId);
				const conflicts = state.conflicts ?? [];
				actions.append(smallButton('Başlat', 'confirm-yes', () => launchFromList(mission, state), state.busy));
				const raise = Conflict().raiseLabel(conflicts);
				if (raise !== null) {
					const button = smallButton(raise, 'confirm-raise',
						() => launchFromList(mission, state, Conflict().raiseM(conflicts)), state.busy);
					button.title = state.busy ? 'İşlem sürüyor' : 'Görevin bütün noktaları bu başlatmada yükseltilir; '
						+ 'kayıtlı görev değişmez';
					actions.append(button);
				}
				actions.append(smallButton('Vazgeç', 'ghost', () => {
					state.confirming = false;
					renderList();
				}, state.busy));
				row.append(text);
				if (conflicts.length > 0) {
					const warnings = document.createElement('div');
					warnings.className = 'conflict-warnings';
					warnings.append(...conflictLines(conflicts));
					row.append(warnings);
				}
				row.append(actions);
			} else {
				const start = smallButton('Başlat', 'launch-start', () => {
					state.confirming = true;
					state.conflicts = [];
					state.error = null;
					renderList();
					const droneId = state.droneId;
					missionConflicts(mission.id, droneId).then((conflicts) => {
						if (listLaunch === state && state.confirming && state.droneId === droneId && conflicts.length) {
							state.conflicts = conflicts;
							renderList();
						}
					});
				}, blockReason !== null);
				start.title = blockReason ?? '';
				if (hooks.commandBlock() !== null) {
					text.textContent = blockReason;
					row.append(text);
				}
				actions.append(select, start, smallButton('Vazgeç', 'ghost', () => {
					listLaunch = null;
					renderList();
				}));
				row.append(actions);
			}
			if (state.error) {
				const error = document.createElement('div');
				error.className = 'mission-error';
				error.textContent = state.error;
				row.append(error);
				if (state.fixable) {
					row.append(smallButton('Önce Otomatik düzelt', 'suggested', () => {
						listLaunch = null;
						guardDirty(() => {
							openEditor(mission);
							autofix();
						});
					}));
				}
			}
			row.addEventListener('click', (event) => event.stopPropagation());
			return row;
		}

		async function launchFromList(mission, state, altOffsetM = 0) {
			state.busy = true;
			renderList();
			try {
				await startLaunch(mission.id, state.droneId, altOffsetM);
				if (listLaunch === state) {
					listLaunch = null;
				}
			} catch (error) {
				state.confirming = false;
				state.error = launchErrorText(error);
				state.fixable = Boolean(error.problem?.legs || error.problem?.waypointsInZone?.length);
			} finally {
				state.busy = false;
				renderList();
			}
		}

		function smallButton(text, cls, onClick, disabled = false) {
			const button = document.createElement('button');
			button.type = 'button';
			button.className = cls;
			button.textContent = Ui.upper(text);
			button.disabled = disabled;
			button.title = disabled ? 'İşlem sürüyor' : '';
			button.addEventListener('click', (event) => {
				event.stopPropagation();
				onClick();
			});
			return button;
		}

		function droneSelect(selected) {
			const select = document.createElement('select');
			select.setAttribute('aria-label', 'Görevi uçacak İHA');
			const drones = hooks.drones();
			if (drones.length === 0) {
				select.append(new Option('İHA yok', ''));
			}
			drones.forEach((drone) => {
				const text = drone.online ? drone.label : `${drone.label} (çevrimdışı)`;
				select.append(new Option(text, String(drone.droneId), false, drone.droneId === selected));
			});
			return select;
		}

		// --- Launch ------------------------------------------------------------------------------

		/** POST /api/missions/{id}/launch; resolves with the MissionLaunchDto, rejects with the 409's problem. */
		async function startLaunch(missionId, droneId, altOffsetM = 0) {
			const launch = await postJson(`/api/missions/${missionId}/launch`, withOffset({ droneId }, altOffsetM));
			handleLaunch(launch);
			return launch;
		}

		function launchQuestion(mission, droneId) {
			const label = hooks.droneLabel(droneId);
			const drone = hooks.drones().find((d) => d.droneId === droneId);
			const question = `"${mission.name}" ${label} ile başlatılsın mı?`;
			if (drone?.onGround) {
				const alt = Math.min(TAKEOFF_MAX_ALT_M, Math.max(TAKEOFF_MIN_ALT_M, Math.round(mission.waypoints[0].alt)));
				return `${question} ${label} önce ${alt} m'ye kalkacak, sonra görevi AUTO modda uçacak.`;
			}
			return `${question} ${label} görevi ilk noktadan AUTO modda uçacak.`;
		}

		/** The refusal of a launch; one that crosses zones suggests "Otomatik düzelt". */
		function launchErrorText(error) {
			const legs = error.problem?.legs;
			if (!legs) {
				return error.message;
			}
			const blocked = legs.filter((leg) => leg.blocked).map(legText);
			const inZone = error.problem.waypointsInZone ?? [];
			const parts = [...blocked];
			if (inZone.length > 0) {
				parts.push(`bölgedeki noktalar: ${inZone.map((i) => i + 1).join(', ')}`);
			}
			return `${error.message}${parts.length ? `: ${parts.join('; ')}` : ''}. Önce "Otomatik düzelt" kullanın.`;
		}

		/**
		 * The index of the leg the drone flies (assignedLegs), or null without a known item. Leg i goes from waypoint i
		 * to i + 1 (a loop's last leg back to the first); the drone flying to item seq is on leg seq - 2, or on the
		 * closing leg when it flies back to the first waypoint after a lap.
		 */
		function activeLeg(mission, assignment, state) {
			const n = mission.waypoints.length;
			const seq = state?.status?.missionSeq ?? assignment.lastSeq ?? null;
			if (seq != null && seq >= 2 && seq <= n) {
				return seq - 2;
			}
			return seq != null && mission.loop && (seq > n || (seq === 1 && (state?.missionLap ?? 1) > 1)) ? n - 1 : null;
		}

		/** The mission's legs as [{ from, to, kind }], kind being 'done', 'active' or 'next' (DESIGN.md 6). */
		function assignedLegs(mission, assignment, state) {
			const n = mission.waypoints.length;
			const active = activeLeg(mission, assignment, state);
			return Array.from({ length: mission.loop ? n : n - 1 }, (_, i) => ({ from: i, to: (i + 1) % n,
				kind: active === null || i > active ? 'next' : (i === active ? 'active' : 'done') }));
		}

		/** droneId -> the "seq|lap" its assigned mission was last drawn with, so it is redrawn only when that changes. */
		const assignedKeys = new Map();

		/** Each drone's assigned mission in the drone's color; not interactive. */
		function renderAssigned() {
			assignedLayer.clearLayers();
			assignedKeys.clear();
			assignments.forEach((assignment) => drawAssigned(assignment));
		}

		/** Redraws a drone's assigned mission when the leg it flies changed (from updateProgress). */
		function refreshAssigned() {
			assignments.forEach((assignment) => {
				if (assignedKeys.get(assignment.droneId)?.key !== assignedKey(assignment)) {
					drawAssigned(assignment);
				}
			});
		}

		function assignedKey(assignment) {
			const state = hooks.droneState(assignment.droneId);
			return `${state?.status?.missionSeq ?? assignment.lastSeq ?? ''}|${state?.missionLap ?? ''}`;
		}

		/**
		 * DESIGN.md 6: the active leg solid, the coming legs dashed, the flown legs faded. Without a known item every
		 * leg is dashed.
		 */
		function drawAssigned(assignment) {
			const drawn = assignedKeys.get(assignment.droneId);
			if (drawn) {
				assignedLayer.removeLayer(drawn.layer);
			}
			const mission = missions.find((m) => m.id === assignment.missionId);
			if (!mission) {
				assignedKeys.delete(assignment.droneId);
				return;
			}
			const state = hooks.droneState(assignment.droneId);
			const points = mission.waypoints.map((p) => L.latLng(p.lat, p.lon));
			const styles = {
				next: { weight: 1.5, opacity: 0.8, dashArray: '6 4' },
				active: { weight: 2.5, opacity: 0.95, dashArray: null },
				done: { weight: 1.5, opacity: 0.3, dashArray: null },
			};
			const color = hooks.droneColor(assignment.droneId);
			const layer = L.layerGroup().addTo(assignedLayer);
			assignedLegs(mission, assignment, state).forEach(({ from, to, kind }) => {
				L.polyline([points[from], points[to]], { ...styles[kind], color, interactive: false }).addTo(layer);
			});
			assignedKeys.set(assignment.droneId, { key: assignedKey(assignment), layer });
		}

		/** The drone's launch while it runs or shortly after it failed, or null. */
		function shownLaunch(droneId) {
			const launch = launches.get(droneId);
			return launch && (ACTIVE_LAUNCH.has(launch.status) || (launch.status === 'FAILED'
				&& Date.now() - Date.parse(launch.updatedAt) < FAILED_LAUNCH_POPUP_MS)) ? launch : null;
		}

		/**
		 * The drone's mission for its card and the list: { name, seq, count, lap, fraction, phase, toFirstM, launch }, or null
		 * without an assigned mission. While a launch runs (or shortly after it failed) launch is its step's
		 * text ("Kalkıyor..."). fraction (0..1, by distance) and lap come from the core (missionProgress,
		 * missionLap) and are null while unknown.
		 */
		function progress(state) {
			const launch = shownLaunch(state.droneId);
			const assignment = assignments.get(state.droneId);
			if (launch) {
				return { name: launch.missionName, seq: null, count: assignment?.waypointCount ?? 0, lap: null,
					fraction: null, phase: null, toFirstM: null, launch: launchLabel(launch.status) };
			}
			if (!assignment) {
				return null;
			}
			const count = assignment.waypointCount;
			const seq = state.status?.missionSeq;
			// A looped mission's DO_JUMP (count + 1) is the way back to the first waypoint.
			const current = seq != null && seq >= 1 && seq <= count + 1 ? Math.min(seq, count) : assignment.lastSeq;
			return {
				name: assignment.missionName,
				seq: current ?? null,
				count,
				lap: state.missionLap ?? null,
				// The percentage starts at the first waypoint: before it the line says how far that is.
				fraction: state.missionPhase === 'APPROACH' ? null : state.missionProgress ?? null,
				phase: state.missionPhase ?? null,
				toFirstM: state.missionToFirstM ?? null,
				launch: null,
			};
		}

		// --- Editor --------------------------------------------------------------------

		function openEditor(mission) {
			if (hooks.editBlock() !== null) {
				return;
			}
			hooks.onEditStart();
			stopMoving();
			if (!editor) {
				doubleClickZoomWasOn = map.doubleClickZoom.enabled();
				map.doubleClickZoom.disable();
			}
			editor = {
				id: mission?.id ?? null,
				name: mission?.name ?? '',
				loop: mission?.loop ?? false,
				waypoints: (mission?.waypoints ?? []).map((p) => ({ ...p })),
				dirty: false,
				validation: null,
				validationVersion: -1,
				droneLeg: null,
				confirm: null,
				busy: false,
				error: null,
				info: null,
				/** True in "Görevi taşı" mode: a drag on the map moves the whole mission. */
				moving: false,
			};
			version++;
			autofixEl.classList.remove('suggested');
			nameEl.value = editor.name;
			loopEl.checked = editor.loop;
			editorEl.hidden = false;
			map.getContainer().classList.add('editing-mission');
			previewLayer.clearLayers();
			renderMarkers();
			renderLegs();
			renderPanel();
			renderList();
			scheduleValidate();
			// Choosing a mission only draws it: the map keeps its position and zoom ("Göreve git" moves it).
			if (editor.waypoints.length === 0) {
				nameEl.focus();
			}
		}

		/** Fits the view to the open mission (and extra points), clear of the drawer and the panels over the map. */
		function fitMission(extra = []) {
			fitWaypoints(editor.waypoints, extra);
		}

		function fitWaypoints(waypoints, extra = []) {
			const bounds = Logic.boundsOf(waypoints, extra);
			if (bounds && !hooks.focusPlaces(bounds.map(([lat, lon]) => ({ lat, lon })))) {
				const options = Logic.fitOptions(hooks.obscuredRightPx());
				const left = hooks.obscuredLeftPx?.() ?? 0;
				options.paddingTopLeft = [options.paddingTopLeft[0] + left, options.paddingTopLeft[1]];
				map.fitBounds(bounds, options);
			}
		}

		function closeEditor() {
			if (!editor) {
				return;
			}
			stopMoving();
			editor = null;
			version++;
			hooks.onEditEnd();
			clearTimeout(validateTimer);
			editLayer.clearLayers();
			previewLayer.clearLayers();
			markers = [];
			editorEl.hidden = true;
			map.getContainer().classList.remove('editing-mission');
			if (doubleClickZoomWasOn) {
				map.doubleClickZoom.enable();
			}
			renderList();
		}

		/** Runs the action at once, or after a confirmation when the open mission has unsaved changes. */
		function guardDirty(action) {
			if (editor?.dirty && editor.waypoints.length > 0) {
				askConfirm('Kaydedilmemiş değişiklikler silinsin mi?', 'Değişiklikleri sil', () => {
					editor.dirty = false;
					cancelConfirm();
					action();
				});
				return;
			}
			action();
		}

		/** After every change of the waypoints or the loop: redraw and validate again. */
		function changed() {
			editor.dirty = true;
			editor.droneLeg = null;
			editor.info = null;
			version++;
			renderMarkers();
			renderLegs();
			renderPanel();
			scheduleValidate();
		}

		/** In "Görevi taşı" mode the click that ends a drag must not add a waypoint. */
		const takesPoint = () => Boolean(editor) && !hooks.isMapBusy() && !editor.confirm && !editor.busy && !editor.moving;

		map.on('click', (event) => {
			const latLng = event.latlng.wrap();
			addWaypoint(latLng.lat, latLng.lng);
		});

		/** A click on the 2D map or on the 3D view's terrain: the next waypoint, as high as the last one. */
		function addWaypoint(lat, lon) {
			if (!takesPoint()) {
				return;
			}
			if (editor.waypoints.length >= MAX_WAYPOINTS) {
				showError(`En fazla ${MAX_WAYPOINTS} nokta eklenebilir`);
				return;
			}
			const alt = editor.waypoints.at(-1)?.alt ?? DEFAULT_ALT_M;
			editor.waypoints.push({ lat: round7(lat), lon: round7(lon), alt });
			changed();
		}

		function renderMarkers() {
			editLayer.eachLayer((layer) => {
				if (layer instanceof L.Marker) {
					editLayer.removeLayer(layer);
				}
			});
			const inZone = new Set(currentValidation()?.waypointsInZone ?? []);
			const sharp = sharpCorners(currentValidation());
			markers = editor.waypoints.map((point, index) => {
				const marker = L.marker([point.lat, point.lon], {
					icon: pointIcon(index, inZone.has(index), sharp.has(index)),
					draggable: !editor.confirm && !editor.moving,
					// While moving the whole mission, a press on a waypoint moves all of it (beginMissionDrag).
					keyboard: false,
					zIndexOffset: 500,
				}).addTo(editLayer);
				marker.on('drag', (event) => {
					const latLng = event.target.getLatLng();
					point.lat = latLng.lat;
					point.lon = latLng.lng;
					renderLegs(true);
				});
				marker.on('dragend', (event) => {
					const latLng = event.target.getLatLng().wrap();
					point.lat = round7(latLng.lat);
					point.lon = round7(latLng.lng);
					changed();
				});
				marker.on('mousedown', beginMissionDrag);
				marker.on('click', () => {
					if (!editor.moving) {
						openPointPopup(index, marker);
					}
				});
				return marker;
			});
		}

		/** Waypoint indices with a sharp turn (validation warnings). */
		function sharpCorners(validation) {
			return new Set((validation?.warnings ?? []).map((warning) => warning.index));
		}

		function pointIcon(index, inZone, sharp = false) {
			// The number is part of the icon's markup; index is a number, nothing to escape.
			const ring = inZone ? ' in-zone' : (sharp ? ' sharp-turn' : '');
			return L.divIcon({
				className: 'mission-point-marker',
				iconSize: [22, 22],
				iconAnchor: [11, 11],
				html: `<span class="mission-point${ring}" title="${sharp ? 'Keskin dönüş: sapma beklenir' : ''}">${index + 1}</span>`,
			});
		}

		/** The validation of the waypoints as they are now, or null while it is pending. */
		function currentValidation() {
			return editor?.validationVersion === version ? editor.validation : null;
		}

		/**
		 * Legs colored by the validation: blocked red, clear --accent and dashed; gray while the
		 * validation is pending (or while a waypoint is dragged).
		 */
		function renderLegs(dragging = false) {
			editLayer.eachLayer((layer) => {
				if (!(layer instanceof L.Marker)) {
					editLayer.removeLayer(layer);
				}
			});
			const points = editor.waypoints;
			const validation = dragging ? null : currentValidation();
			const legs = new Map((validation?.legs ?? []).map((leg) => [`${leg.from}-${leg.to}`, leg]));
			const pairs = [];
			for (let i = 0; i + 1 < points.length; i++) {
				pairs.push([i, i + 1]);
			}
			if (editor.loop && points.length >= 2) {
				pairs.push([points.length - 1, 0]);
			}
			pairs.forEach(([from, to]) => {
				const leg = legs.get(`${from}-${to}`);
				drawLeg([points[from].lat, points[from].lon], [points[to].lat, points[to].lon], leg);
			});
			// The leg from the drone, known only after a refused assignment.
			const start = editor.droneLeg ? hooks.dronePosition(editor.droneLeg.droneId) : null;
			if (start && points.length > 0) {
				drawLeg(start, [points[0].lat, points[0].lon], editor.droneLeg.leg);
			}
			// Without a validation the waypoint rings are unknown too.
			if (!dragging) {
				const inZone = new Set(validation?.waypointsInZone ?? []);
				const sharp = sharpCorners(validation);
				markers.forEach((marker, index) => marker.setIcon(pointIcon(index, inZone.has(index), sharp.has(index))));
			}
		}

		function drawLeg(from, to, leg) {
			let style;
			if (!leg) {
				style = { color: Ui.color(PENDING_COLOR), weight: 2, opacity: 0.8, dashArray: '4 6' };
			} else if (leg.blocked) {
				style = { color: Ui.color(BLOCKED_COLOR), weight: 3.5, opacity: 0.9, dashArray: null };
			} else {
				style = { color: Ui.color(CLEAR_COLOR), weight: 3, opacity: 0.9, dashArray: '8 6' };
			}
			// In "Görevi taşı" mode every leg is a handle that moves the whole mission.
			const line = L.polyline([from, to], { ...style, interactive: Boolean(leg?.blocked) || editor.moving })
				.addTo(editLayer);
			if (editor.moving) {
				line.on('mousedown', beginMissionDrag);
			} else if (leg?.blocked) {
				line.bindTooltip(`Yasak bölgeden geçiyor: ${leg.zones.join(', ')}`, { sticky: true });
			}
		}

		function openPointPopup(index, marker) {
			if (editor.confirm || editor.busy) {
				return;
			}
			const point = editor.waypoints[index];
			const root = document.createElement('div');
			root.className = 'mission-point-panel';
			root.innerHTML = `
				<h3>Nokta ${index + 1}</h3>
				<label>İRTİFA (${Ui.upper(altitudeReference())})
					<input type="number" min="${MIN_ALT_M}" max="${MAX_ALT_M}" step="1" inputmode="numeric">
					<span>m</span>
				</label>
				<div class="mission-point-actions">
					<button type="button" class="apply primary">UYGULA</button>
					<button type="button" class="ghost remove">SİL</button>
				</div>
				<div class="mission-point-error" hidden></div>`;
			const input = root.querySelector('input');
			const errorBox = root.querySelector('.mission-point-error');
			input.value = String(point.alt);
			const apply = () => {
				const alt = Number(input.value);
				if (input.value.trim() === '' || !Number.isFinite(alt) || alt < MIN_ALT_M || alt > MAX_ALT_M) {
					errorBox.textContent = `İrtifa ${MIN_ALT_M}-${MAX_ALT_M} m arasında olmalı`;
					errorBox.hidden = false;
					return;
				}
				point.alt = Math.round(alt);
				map.closePopup();
				changed();
			};
			root.querySelector('.apply').addEventListener('click', apply);
			input.addEventListener('keydown', (event) => {
				if (event.key === 'Enter') {
					apply();
				}
			});
			root.querySelector('.remove').addEventListener('click', () => {
				editor.waypoints.splice(index, 1);
				map.closePopup();
				changed();
			});
			L.DomEvent.disableClickPropagation(root);
			L.popup({ className: 'mission-popup', offset: [0, -8], minWidth: 150 })
				.setLatLng(marker.getLatLng())
				.setContent(root)
				.openOn(map);
			input.focus();
			input.select();
		}

		// --- Moving the whole mission ---------------------------------------------------------
		//
		// Every waypoint gets the same latitude/longitude offset; altitudes and order are kept.
		// The result is a draft like any other change: validated again, saved only with "Kaydet".

		const NEAR_DRONE_NORTH_M = 1000;
		/** { start: L.LatLng, original: [{lat, lon}], moved } while a drag of the whole mission is under way. */
		let drag = null;
		let mapDraggingWasOn = true;

		function startMoving() {
			if (!editor || editor.moving || editor.waypoints.length === 0 || editor.busy || editor.confirm) {
				return;
			}
			map.closePopup();
			editor.moving = true;
			// Clicks add no waypoints in this mode, so a double click may zoom again.
			if (doubleClickZoomWasOn) {
				map.doubleClickZoom.enable();
			}
			map.getContainer().classList.add('moving-mission');
			renderMarkers();
			renderLegs();
			renderPanel();
		}

		function stopMoving() {
			if (!editor?.moving) {
				return;
			}
			finishDrag();
			editor.moving = false;
			map.doubleClickZoom.disable();
			map.getContainer().classList.remove('moving-mission');
			renderMarkers();
			renderLegs();
			renderPanel();
		}

		/** Sets every waypoint to its original position plus the offset (degrees). */
		function applyOffset(original, dLat, dLon) {
			Logic.offsetWaypoints(original, dLat, dLon).forEach((moved, index) => {
				editor.waypoints[index].lat = moved.lat;
				editor.waypoints[index].lon = moved.lon;
			});
		}

		/**
		 * A press on a waypoint or a leg in "Görevi taşı" mode: the whole mission follows the mouse.
		 * The map's own dragging pauses for this one drag; a press anywhere else pans the map.
		 */
		function beginMissionDrag(event) {
			if (!Logic.startsMissionDrag({ moving: editor?.moving, busy: editor?.busy, confirming: Boolean(editor?.confirm),
				mapBusy: hooks.isMapBusy(), onMission: true })) {
				return;
			}
			// This listener runs before the map's drag handler on the same press, so it never starts.
			mapDraggingWasOn = map.dragging.enabled();
			map.dragging.disable();
			L.DomEvent.preventDefault(event.originalEvent);
			drag = {
				start: event.latlng,
				original: editor.waypoints.map((p) => ({ lat: p.lat, lon: p.lon })),
				moved: false,
			};
			// On the document, so the drag goes on (and ends) when the pointer leaves the map.
			document.addEventListener('mousemove', followDrag);
			document.addEventListener('mouseup', finishDrag, { once: true });
		}

		function followDrag(event) {
			if (!drag) {
				return;
			}
			const latLng = map.mouseEventToLatLng(event);
			drag.moved = true;
			applyOffset(drag.original, latLng.lat - drag.start.lat, latLng.lng - drag.start.lng);
			markers.forEach((marker, index) => marker.setLatLng([editor.waypoints[index].lat, editor.waypoints[index].lon]));
			renderLegs(true);
		}

		function finishDrag() {
			if (!drag) {
				return;
			}
			const { moved } = drag;
			drag = null;
			document.removeEventListener('mouseup', finishDrag);
			document.removeEventListener('mousemove', followDrag);
			if (mapDraggingWasOn) {
				map.dragging.enable();
			}
			if (moved) {
				moveDone();
			}
		}

		/** Rounds the moved waypoints, marks the draft changed and validates it again. */
		function moveDone() {
			editor.waypoints.forEach((point) => {
				point.lat = round7(point.lat);
				point.lon = round7(L.latLng(point.lat, point.lon).wrap().lng);
			});
			changed();
		}

		/** Moves the mission's centroid (mean of its waypoints) 1 km north of the selected drone. */
		function moveNearSelectedDrone() {
			if (!editor || editor.busy || editor.confirm || editor.waypoints.length === 0) {
				return;
			}
			const droneId = hooks.selectedDroneId();
			if (droneId == null) {
				showError('Önce haritada veya listede bir İHA seçin');
				return;
			}
			const position = hooks.dronePosition(droneId);
			if (!position) {
				showError(`${hooks.droneLabel(droneId)}'nin konumu bilinmiyor`);
				return;
			}
			finishDrag();
			const original = editor.waypoints.map((p) => ({ lat: p.lat, lon: p.lon }));
			const { dLat, dLon } = Logic.offsetToNorthOf(original, { lat: position.lat, lon: position.lng },
				NEAR_DRONE_NORTH_M);
			applyOffset(original, dLat, dLon);
			moveDone();
			editor.info = `Görev ${hooks.droneLabel(droneId)}'nin 1 km kuzeyine taşındı; kaydedilmedi`;
			renderPanel();
			fitMission([{ lat: position.lat, lon: position.lng }]);
		}

		// --- Validation ------------------------------------------------------------------

		function draft() {
			return { name: editor.name.trim(), waypoints: editor.waypoints, loop: editor.loop };
		}

		function scheduleValidate() {
			clearTimeout(validateTimer);
			if (!editor || editor.waypoints.length < 2) {
				return;
			}
			validateTimer = setTimeout(validate, VALIDATE_DELAY_MS);
		}

		async function validate() {
			const current = version;
			const opened = editor;
			try {
				const validation = await postJson('/api/missions/validate', draft());
				if (editor !== opened || current !== version) {
					return; // changed meanwhile; a newer validation is on its way
				}
				editor.validation = validation;
				editor.validationVersion = current;
				editor.error = null;
			} catch (error) {
				if (editor !== opened || current !== version) {
					return;
				}
				editor.error = `Doğrulanamadı: ${error.message}`;
			}
			renderLegs();
			renderPanel();
		}

		// --- Panel -------------------------------------------------------------------------

		function renderPanel() {
			if (!editor) {
				return;
			}
			const count = editor.waypoints.length;
			const validation = currentValidation();
			let summary;
			let summaryClass = '';
			let summaryIcon = 'pending';
			if (count < 2) {
				summary = `${count} nokta · en az 2 nokta gerekli`;
				summaryIcon = 'off';
			} else if (!validation) {
				summary = `${count} nokta · doğrulanıyor…`;
			} else if (validation.ok) {
				summary = `${count} nokta · yasak bölgelerden uzak`;
				summaryClass = 'ok';
				summaryIcon = 'ok';
			} else {
				const blocked = validation.legs.filter((leg) => leg.blocked);
				const parts = [];
				if (blocked.length > 0) {
					parts.push(`${blocked.length} bacak yasak bölgeden geçiyor`);
				}
				if (validation.waypointsInZone.length > 0) {
					parts.push(`${validation.waypointsInZone.length} nokta yasak bölgede`);
				}
				summary = `${count} nokta · ${parts.join(' · ')}`;
				summaryClass = 'blocked';
				summaryIcon = 'crit';
			}
			summaryEl.innerHTML = Ui.statusIcon(summaryIcon);
			summaryEl.append(`${summary} · irtifalar ${altitudeReference()}`);
			summaryEl.className = `mission-summary ${summaryClass}`;
			const warnings = validation?.warnings ?? [];
			// The range check (core: validation.range) warns, never blocks; it is not a sharp turn to smooth.
			const range = validation?.range?.exceeds ? validation.range : null;
			const warningTexts = warnings.map((warning) => warning.message);
			if (range) {
				warningTexts.push(range.message);
			}
			warningsEl.hidden = warningTexts.length === 0;
			warningsEl.replaceChildren(...warningTexts.map((text, index) => {
				const item = document.createElement('li');
				item.innerHTML = Ui.statusIcon('warn', 'Uyarı');
				item.append(text);
				if (range && index === warningTexts.length - 1) {
					item.title = range.homeAssumed
						? 'Tahmin: seyir hızı ve batarya tüketimi ayarlarından; ev bilinmediği için dönüş görevin 1. noktasına sayıldı'
						: 'Tahmin: seyir hızı ve İHA\'nın batarya tüketiminden; eve düz çizgi dönüş, iniş ve güvenlik payı dahil';
				}
				return item;
			}));

			const busy = editor.busy || editor.confirm !== null;
			const smoothable = smoothEl.checked && warnings.length > 0;
			autofixEl.disabled = busy || !validation || (validation.ok && !smoothable);
			const busyReason = busy ? 'İşlem sürüyor' : null;
			const tooFew = count === 0 ? 'Görevde henüz nokta yok' : null;
			if (busy) {
				autofixEl.title = busyReason;
			} else if (count < 2) {
				autofixEl.title = 'En az 2 nokta gerekli';
			} else if (!validation) {
				autofixEl.title = 'Görev doğrulanıyor';
			} else if (validation?.waypointsInZone.length) {
				autofixEl.title = 'Bölge içindeki noktalar önce taşınmalı';
			} else if (validation?.ok && !smoothable) {
				autofixEl.title = warnings.length > 0 ? 'Keskin köşeler için "Köşe yumuşatma"yı açın'
					: 'Düzeltilecek bacak ya da köşe yok';
			} else {
				autofixEl.title = '';
			}
			renderDroneOptions();
			const droneId = Number(droneEl.value);
			const reasons = Logic.actionReasons({
				id: editor.id, dirty: editor.dirty, name: editor.name, count, busy: editor.busy,
				confirming: editor.confirm !== null, droneId, validation, launching: isLaunching(droneId),
			});
			reasons.assign = hooks.commandBlock() ?? reasons.assign;
			reasons.launch = hooks.commandBlock() ?? reasons.launch;
			setReason(saveEl, saveReasonEl, reasons.save);
			deleteEl.hidden = editor.id === null;
			deleteEl.disabled = busy;
			deleteEl.title = busyReason ?? '';

			moveEl.textContent = editor.moving ? 'TAŞIMAYI BİTİR' : 'GÖREVİ TAŞI';
			moveEl.classList.toggle('active', editor.moving);
			const in3d = hooks.is3d();
			moveEl.disabled = busy || count === 0 || in3d;
			moveEl.title = busyReason ?? (in3d ? "Görev 2D'de taşınır" : tooFew ?? '');
			const selected = hooks.selectedDroneId();
			toDroneEl.disabled = busy || count === 0 || selected == null;
			toDroneEl.title = busyReason ?? tooFew ?? (selected == null
				? 'Önce haritada veya listede bir İHA seçin'
				: `Görevin ortası ${hooks.droneLabel(selected)}'nin 1 km kuzeyine taşınır`);
			hintEl.textContent = editor.moving
				? 'Görevi çizgisinden veya bir noktasından tutup sürükleyin; şekli ve irtifalar korunur. Boş alanda '
					+ 'sürüklemek haritayı kaydırır. Bitirmek için "Taşımayı bitir" veya ESC.'
				: in3d ? hooks.pointBlock() ?? "Nokta eklemek için araziye tıklayın; son noktanın irtifasını alır. Taşıma, irtifa ve "
					+ `silme 2D'de yapılır.${Number(droneEl.value) ? '' : ' İHA seçilene kadar noktalar yerden bu yükseklikte çizilir.'}`
				: 'Nokta eklemek için haritaya tıklayın. Noktayı sürükleyerek taşıyın, tıklayarak irtifasını '
					+ 'değiştirin veya silin.';

			assignEl.disabled = reasons.assign !== null;
			assignEl.title = reasons.assign ?? '';
			// One line for both: the launch's reason includes the assignment's.
			setReason(launchEl, assignReasonEl, reasons.launch);

			confirmEl.hidden = editor.confirm === null;
			if (editor.confirm) {
				confirmTextEl.textContent = editor.confirm.text;
				confirmYesEl.textContent = Ui.upper(editor.confirm.yesLabel);
				confirmYesEl.disabled = editor.busy;
				confirmYesEl.title = editor.busy ? 'İşlem sürüyor' : '';
				confirmNoEl.textContent = Ui.upper(editor.confirm.noLabel ?? 'Vazgeç');
			}
			const conflicts = editor.confirm?.conflicts ?? [];
			confirmWarningsEl.replaceChildren(...conflictLines(conflicts));
			confirmWarningsEl.hidden = conflicts.length === 0;
			const raise = Conflict().raiseLabel(conflicts);
			confirmRaiseEl.hidden = raise === null;
			confirmRaiseEl.textContent = raise === null ? '' : Ui.upper(raise);
			confirmRaiseEl.disabled = editor.busy;
			confirmRaiseEl.title = editor.busy ? 'İşlem sürüyor' : 'Görevin bütün noktaları bu gönderimde yükseltilir; '
				+ 'kayıtlı görev değişmez';
			errorEl.hidden = !editor.error;
			errorEl.textContent = editor.error ?? '';
			infoEl.hidden = !editor.info;
			infoEl.textContent = editor.info ?? '';
			markers.forEach((marker) => {
				if (marker.dragging) {
					if (busy || editor.moving) {
						marker.dragging.disable();
					} else {
						marker.dragging.enable();
					}
				}
			});
			updatePrimary();
		}

		/**
		 * A disabled button says why on hover and in a short line below it; "İşlem sürüyor" only on
		 * hover, it passes by itself.
		 */
		function setReason(button, lineEl, reason) {
			button.disabled = reason !== null;
			button.title = reason ?? '';
			lineEl.textContent = reason ?? '';
			lineEl.hidden = reason === null || reason === 'İşlem sürüyor';
		}

		function assignBlockReason(droneId, validation) {
			return hooks.commandBlock() ?? Logic.actionReasons({ id: editor.id, dirty: editor.dirty, name: editor.name,
				count: editor.waypoints.length, droneId, validation }).assign;
		}

		function renderDroneOptions() {
			const selected = droneEl.value;
			const drones = hooks.drones();
			const options = drones.map((drone) => {
				const option = document.createElement('option');
				option.value = String(drone.droneId);
				option.textContent = drone.online ? drone.label : `${drone.label} (çevrimdışı)`;
				return option;
			});
			if (options.length === 0) {
				const option = document.createElement('option');
				option.value = '';
				option.textContent = 'İHA yok';
				options.push(option);
			}
			const signature = options.map((o) => `${o.value}:${o.textContent}`).join('|');
			if (droneEl.dataset.signature !== signature) {
				droneEl.replaceChildren(...options);
				droneEl.dataset.signature = signature;
				if (options.some((o) => o.value === selected)) {
					droneEl.value = selected;
				}
			}
		}

		function askConfirm(text, yesLabel, onYes, noLabel) {
			editor.confirm = { text, yesLabel, onYes, noLabel };
			map.closePopup();
			renderPanel();
			confirmYesEl.focus();
		}

		function cancelConfirm() {
			if (!editor?.confirm) {
				return;
			}
			editor.confirm = null;
			previewLayer.clearLayers();
			renderPanel();
		}

		function showError(message) {
			editor.error = message;
			renderPanel();
		}

		/** Runs one request with the panel locked; its error goes to the error line. */
		async function run(task) {
			editor.busy = true;
			editor.error = null;
			editor.info = null;
			renderPanel();
			const opened = editor;
			try {
				await task();
			} catch (error) {
				if (editor === opened) {
					editor.error = error.message;
				}
			} finally {
				if (editor === opened) {
					editor.busy = false;
					renderPanel();
				}
			}
		}

		// --- Actions -------------------------------------------------------------------------

		/** Saves the mission as it is in the editor; resolves with the stored MissionDto. */
		async function save(waypoints) {
			if (editor.name.trim() === '') {
				showError('Kaydetmek için görev adı girin');
				nameEl.focus();
				return null;
			}
			let saved = null;
			await run(async () => {
				const body = { ...draft(), waypoints: waypoints ?? editor.waypoints };
				saved = editor.id === null
					? await postJson('/api/missions', body)
					: await request(`/api/missions/${editor.id}`, {
						method: 'PUT',
						headers: { 'Content-Type': 'application/json' },
						body: JSON.stringify(body),
					});
				editor.id = saved.id;
				editor.name = saved.name;
				nameEl.value = saved.name;
				if (waypoints) {
					editor.waypoints = saved.waypoints.map((p) => ({ ...p }));
					version++;
					renderMarkers();
					renderLegs();
					scheduleValidate();
				}
				editor.dirty = false;
				editor.info = 'Kaydedildi';
				load();
			});
			if (saved) {
				warnFlyingOldVersion(saved.id);
			}
			return saved;
		}

		/**
		 * After an edit: the drones that fly this mission keep its old version until it is uploaded
		 * again. Asks whether to upload the new one (the core checks it against the zones first, 409
		 * when it does not pass) or to go on with the old one. A drone on the ground is left alone: its
		 * next launch uploads the new version anyway.
		 */
		function warnFlyingOldVersion(missionId) {
			const flying = hooks.drones().filter((drone) => drone.flightPhase != null && !drone.onGround
				&& assignments.get(drone.droneId)?.missionId === missionId);
			if (flying.length === 0) {
				return;
			}
			const names = flying.map((drone) => drone.label).join(', ');
			askConfirm(`${names} bu görevin eski sürümünü uçuyor.`, 'Yeniden yükle', () => {
				editor.confirm = null;
				run(async () => {
					for (const drone of flying) {
						await postJson(`/api/missions/${missionId}/reload`, { droneId: drone.droneId });
					}
					editor.info = `${names}: güncel sürüm yükleniyor`;
					load();
				});
			}, 'Eski sürümle devam');
		}

		/** Shows the detours on the map and saves them once confirmed. */
		function autofix() {
			run(async () => {
				const fix = await postJson(`/api/missions/autofix?smoothCorners=${smoothEl.checked}`, draft());
				const added = new Set(fix.addedWaypoints);
				previewLayer.clearLayers();
				const points = fix.mission.waypoints.map((p) => L.latLng(p.lat, p.lon));
				const previewColor = Ui.color(PREVIEW_COLOR);
				const options = { color: previewColor, weight: 3, opacity: 0.95, dashArray: '2 6', interactive: false };
				(editor.loop ? L.polygon(points, { ...options, fill: false }) : L.polyline(points, options))
					.addTo(previewLayer);
				points.forEach((point, index) => {
					if (added.has(index)) {
						L.circleMarker(point, {
							radius: 5, color: previewColor, weight: 2, fillColor: Ui.color('--bg-1'), fillOpacity: 1,
							interactive: false,
						}).addTo(previewLayer);
					}
				});
				if (added.size === 0) {
					editor.info = smoothEl.checked ? 'Düzeltilecek bacak ya da köşe yok' : 'Düzeltilecek bacak yok';
					previewLayer.clearLayers();
					return;
				}
				askConfirm(`${added.size} ara nokta eklenecek (turuncu). Uygulanıp görev kaydedilsin mi?`, 'Uygula ve kaydet',
					() => applyFix(fix));
			});
		}

		async function applyFix(fix) {
			editor.confirm = null;
			previewLayer.clearLayers();
			if (editor.name.trim() === '') {
				// Not saved without a name; the fix still goes into the editor.
				editor.waypoints = fix.mission.waypoints.map((p) => ({ ...p }));
				changed();
				showError('Düzeltme uygulandı; kaydetmek için görev adı girin');
				nameEl.focus();
				return;
			}
			const saved = await save(fix.mission.waypoints);
			if (saved) {
				editor.info = `${fix.addedWaypoints.length} ara nokta eklendi ve kaydedildi`;
				renderPanel();
			}
		}

		function deleteMission() {
			const id = editor.id;
			editor.confirm = null;
			run(async () => {
				await request(`/api/missions/${id}`, { method: 'DELETE' });
				editor.dirty = false;
				closeEditor();
				load();
			});
		}

		function askAssign() {
			const droneId = Number(droneEl.value);
			if (assignBlockReason(droneId, currentValidation()) !== null) {
				return;
			}
			const label = hooks.droneLabel(droneId);
			askConfirm(`"${editor.name}" görevi ${label}'ye atansın mı? ${label} görevi ilk noktadan başlayarak AUTO `
				+ 'modda uçacak.', 'Ata', () => assign(droneId));
			checkConflicts(droneId, (offset) => assign(droneId, offset));
		}

		/**
		 * The check before a command for the open confirmation: its warnings and its raise button appear when the
		 * core finds conflicts (never blocking), for as long as that confirmation stays open.
		 */
		function checkConflicts(droneId, onRaise) {
			const confirm = editor.confirm;
			missionConflicts(editor.id, droneId).then((conflicts) => {
				if (editor?.confirm !== confirm || conflicts.length === 0) {
					return;
				}
				confirm.conflicts = conflicts;
				confirm.onRaise = () => onRaise(Conflict().raiseM(conflicts));
				renderPanel();
			});
		}

		/** @param altOffsetM every waypoint this much higher in this upload only (the "+30 m" of the check) */
		function assign(droneId, altOffsetM = 0) {
			editor.confirm = null;
			const id = editor.id;
			run(async () => {
				try {
					const command = await postJson(`/api/missions/${id}/assign`, withOffset({ droneId }, altOffsetM));
					hooks.onCommand(command);
					editor.info = `${hooks.droneLabel(droneId)}'ye gönderildi`;
					load();
				} catch (error) {
					showRefusedLegs(error, droneId);
					throw error;
				}
			});
		}

		/** Refused by the validation from the drone's position: color the legs as the core judged them. */
		function showRefusedLegs(error, droneId) {
			const legs = error.problem?.legs;
			if (!legs) {
				return;
			}
			const droneLeg = legs.find((leg) => leg.from == null);
			editor.validation = { ok: false, legs, waypointsInZone: error.problem.waypointsInZone ?? [] };
			editor.validationVersion = version;
			editor.droneLeg = droneLeg ? { droneId, leg: droneLeg } : null;
			renderLegs();
			error.message = launchErrorText(error);
		}

		function askLaunch() {
			const droneId = Number(droneEl.value);
			if (assignBlockReason(droneId, currentValidation()) !== null || isLaunching(droneId)) {
				return;
			}
			const mission = { name: editor.name, waypoints: editor.waypoints };
			askConfirm(launchQuestion(mission, droneId), 'Başlat', () => launchFromEditor(droneId));
			checkConflicts(droneId, (offset) => launchFromEditor(droneId, offset));
		}

		function launchFromEditor(droneId, altOffsetM = 0) {
			editor.confirm = null;
			const id = editor.id;
			run(async () => {
				try {
					await startLaunch(id, droneId, altOffsetM);
					editor.info = `${hooks.droneLabel(droneId)} için başlatma gönderildi`;
				} catch (error) {
					if (error.problem?.legs) {
						autofixEl.classList.add('suggested');
					}
					showRefusedLegs(error, droneId);
					throw error;
				}
			});
		}

		async function importFile(file) {
			fileEl.value = '';
			if (!file) {
				return;
			}
			let text;
			try {
				text = await file.text();
			} catch {
				window.alert('Dosya okunamadı');
				return;
			}
			const name = file.name.replace(/\.[^.]*$/, '').slice(0, NAME_MAX_LENGTH);
			try {
				const mission = await request(`/api/missions/import?name=${encodeURIComponent(name)}`, {
					method: 'POST',
					headers: { 'Content-Type': 'text/plain; charset=utf-8' },
					body: text,
				});
				await load();
				openEditor(mission);
				// A new file may lie anywhere: unlike a choice from the list, the import shows it.
				fitMission();
				editor.info = `${mission.waypoints.length} nokta içe aktarıldı${mission.loop ? ' (döngü)' : ''}`;
				renderPanel();
			} catch (error) {
				window.alert(`İçe aktarılamadı: ${error.message}`);
			}
		}

		document.addEventListener('keydown', (event) => {
			if (event.key !== 'Escape' || !editor) {
				return;
			}
			if (editor.confirm) {
				cancelConfirm();
			} else if (editor.moving) {
				stopMoving();
			}
		});

		return {
			load,
			/** The stored missions (MissionDto). */
			list: () => missions,
			setChanged,
			progress,
			progressParts,
			updateProgress,
			launchLabel,
			isEditing: () => editor !== null,
			takesPoint,
			addWaypoint,
			/** The 3D view opened or closed: moving the whole mission is done on the 2D map only. */
			viewChanged: () => {
				if (hooks.is3d()) {
					stopMoving();
				}
				if (editor) {
					renderPanel();
				}
			},
			/** The mission in the editor for the 3D view, its legs colored by the validation as in renderLegs(). */
			draftRoute: () => {
				if (!editor || editor.waypoints.length === 0) {
					return null;
				}
				const points = editor.waypoints.map((p) => ({ ...p }));
				const checked = new Map((currentValidation()?.legs ?? []).map((leg) => [`${leg.from}-${leg.to}`, leg]));
				const kind = (leg) => (leg ? (leg.blocked ? 'blocked' : 'clear') : 'pending');
				const legs = points.slice(1).map((_, i) => ({ from: i, to: i + 1 }));
				if (editor.loop && points.length >= 2) {
					legs.push({ from: points.length - 1, to: 0 });
				}
				legs.forEach((leg) => {
					leg.kind = kind(checked.get(`${leg.from}-${leg.to}`));
				});
				const droneId = Number(droneEl.value) || null;
				// Without a drone there is no home to measure from: over the ground, which the hint says.
				const frame = droneId === null ? 'TERRAIN' : Logic.altitudeFrame(settings.altitudeFrame, hooks.droneState(droneId));
				return { id: 'mission-draft', key: JSON.stringify([points, legs, droneId]), droneId, tone: '--accent', points, legs, frame,
					numbered: 'always' };
			},
			/** The assigned missions for the 3D view (hooks.routes of view3d.js). */
			assignedRoutes: () => [...assignments.values()].flatMap((assignment) => {
				const mission = missions.find((m) => m.id === assignment.missionId);
				if (!mission) {
					return [];
				}
				const state = hooks.droneState(assignment.droneId);
				return [{ id: `mission-${assignment.droneId}`, key: `${JSON.stringify(mission.waypoints)}|${mission.loop}|${assignedKey(assignment)}`,
					droneId: assignment.droneId, points: mission.waypoints, legs: assignedLegs(mission, assignment, state),
					frame: Logic.altitudeFrame(settings.altitudeFrame, state), numbered: true }];
			}),
			/** The assigned missions' lines, which are about the live drones, on or off the map. */
			setMapVisible: (visible) => {
				if (visible) {
					assignedLayer.addTo(map);
				} else {
					assignedLayer.remove();
				}
			},
			/** hooks.commandBlock() changed: an open question goes, the buttons say the reason or work again. */
			refreshBlock: () => {
				if (listLaunch && !listLaunch.busy) {
					listLaunch.confirming = false;
				}
				renderList();
				if (editor) {
					if (!editor.busy) {
						cancelConfirm();
					}
					renderPanel();
				}
			},
			/** The drone list or the drones' link changed: refresh the assign list. */
			refreshDrones: () => {
				if (editor) {
					renderPanel();
				}
			},
		};
	}

	return { attach };
})();
