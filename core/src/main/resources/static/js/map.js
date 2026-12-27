'use strict';

/*
 * Live drone map. Draws the current state from GET /api/drones, then follows
 * the /topic/drones broadcasts over STOMP (/ws). Each broadcast carries the
 * full state of every drone, including its link status.
 *
 * The page's shell (top bar, icon rail, the single drawer, theme, Esc/F keys) is
 * layout.js; this file fills the drawers: "Filo" (drone list), "Alarmlar",
 * "Katmanlar" (trails, onboard fences), and hands "Görevler" and "Bölgeler" to
 * missions.js and geofences.js.
 *
 * Alarms are loaded from GET /api/alarms and then follow the change events on
 * /topic/alarms: the full list is in the drawer, the first ones are stacked at the
 * top right of the map and the top bar counts them. Only an unacknowledged critical
 * alarm blinks; Space acknowledges the selected drone's (else the first) one.
 *
 * Drones are drawn as APP-6 / MIL-STD-2525 symbols (milsymbol: friendly air, unmanned aerial
 * vehicle, 36 px, frame filled with the drone's color and a fixed-wing airplane inside; gray while
 * STALE or LOST) or, as chosen in "Katmanlar", as a simple airplane turned to the heading. Next to each a mono label "IHA-2 / 098m / 22" (name / altitude / speed) and a
 * speed vector as long as the way flown in 30 s. A drone whose data is stale (STALE or LOST) is
 * faded everywhere (symbol, label, trail, list row, card values) and shows its data's age; a LOST
 * one stays at its last known position and loses its vector.
 *
 * Clicking a drone (icon, list, alarm or keys 1-9) selects it: a card at the bottom
 * of the map shows its values (compass tape, attitude indicator, altitude and speed,
 * mission progress) and command buttons. Command results arrive on
 * /topic/commands and are shown as toasts. Dangerous commands (Havalan, Göreve devam,
 * Eve dön, İniş, Motoru kapat) ask for a confirmation that names the action and the drone.
 * "Noktaya git" asks POST /api/drones/{id}/route/preview for the route around the
 * no-fly zones first and shows it dashed; the core may send the GOTO as a ROUTE. The
 * route then stays on the map, thin, until the drone reaches the target or gets
 * another command.
 * Shared command helpers are in commands.js.
 *
 * No-fly zones are drawn, created and edited by geofences.js; this file loads
 * them and forwards the /topic/geofences updates.
 *
 * The zones uploaded to each autopilot (onboard fences) come from
 * GET /api/drones/{id}/fence and /topic/fence: their state is a line of the drone's
 * card, and the "Otopilot sınırlarını göster" switch draws the selected drone's
 * simplified polygons.
 *
 * Missions are listed, edited, checked and assigned by missions.js in the "Görevler"
 * drawer; this file forwards /topic/missions to it, draws nothing of them itself and
 * shows the assigned mission and its progress on the drone's card.
 *
 * Operations are listed, edited and carried out by operations.js in the "Operasyonlar" drawer, which also
 * fills the top bar's running time; this file forwards /topic/operations to it, shows what a change did
 * for each drone in a toast and names the drone's running operation on its card.
 *
 * A recorded operation is replayed on the same map (replay.js, replay-logic.js; docs/design/3d-gorunum.md). There are two
 * sources of drones, `live` and `replayed`, each with its own layers, list and alarms; the map, the card and the list
 * show the one that is the `view`. The live one is updated all the time, also while it is hidden, so leaving the replay
 * shows the live state at once. While a replay is open no command can be given, and the alarm stack and badge stay live.
 *
 * The base map is OpenStreetMap under a CSS filter of the theme (--tile-filter): dim and low
 * contrast in the dark theme, so the tiles do not compete with the symbols (CARTO Dark Matter
 * needs an API key).
 *
 * Colors come from the tokens of map.css (OtonomUi.color); status icons from ui.js.
 */
(() => {
	const Ui = window.OtonomUi;
	const Auth = window.OtonomAuth;
	/** "SİM ARIZASI: …" badges (sim-fault-logic.js); the core sends simFaults only in the sim profile. */
	const SimFaultLogic = window.OtonomSimFaults;
	/** Texts of the estimated impact point of a drone that cannot make it home (impact-logic.js). */
	const Impact = window.OtonomImpact;
	/** Texts and rules of the collision warning between two drones (conflict-logic.js). */
	const Conflict = window.OtonomConflict;
	/** The GPS spoofing badge of the card and the list row (gps-spoof-logic.js). */
	const ReplayLogic = window.OtonomReplayLogic;
	const GpsSpoof = window.OtonomGpsSpoof;
	const MissionLogic = window.OtonomMissionLogic;
	const CENTER = [38.6069, 39.2914]; // Elazığ Airport
	const ZOOM = 14;
	const RECONNECT_DELAY_MS = 2000;

	// --- Trail settings ------------------------------------------------------------

	/** How long a position stays on the trail by default; the "Katmanlar" drawer can change it. */
	const DEFAULT_TRAIL_DURATION_MS = 10 * 60 * 1000;
	/** A new position closer than this to the trail's last point is not added (e.g. a plane waiting on the ground). */
	const TRAIL_MIN_DISTANCE_M = 5;
	/** Hard limit per drone, so an unlimited trail cannot exhaust the browser's memory. */
	const TRAIL_MAX_POINTS = 20000;
	/** How often trails of drones that send nothing are cut to the selected duration. */
	const TRAIL_PRUNE_INTERVAL_MS = 5000;
	/**
	 * A trail is drawn as one polyline per this much time. Each new piece is
	 * brought to the front, so where trails cross, the most recent pass is on top.
	 */
	const TRAIL_SEGMENT_MS = 10 * 1000;
	/** Choices of the "Katmanlar" drawer; Infinity means unlimited. */
	const TRAIL_DURATIONS = [
		{ label: '1 dk', ms: 60 * 1000 },
		{ label: '10 dk', ms: 10 * 60 * 1000 },
		{ label: '30 dk', ms: 30 * 60 * 1000 },
		{ label: 'Sınırsız', ms: Infinity },
	];
	/** Drone colors (symbol frame, trail, route), picked by drone number: the --uav-N tokens of map.css. */
	const DRONE_COLOR_TOKENS = ['--uav-1', '--uav-2', '--uav-3', '--uav-4', '--uav-5', '--uav-6', '--uav-7', '--uav-8'];
	const TRAIL_OPACITY = 0.85;

	// --- Map symbols ----------------------------------------------------------------

	/**
	 * MIL-STD-2525D SIDC of a friendly unmanned aerial vehicle: version 10, standard identity 03
	 * (friend), symbol set 01 (air), status 0 (present), entity 110300 (military, unmanned aerial
	 * vehicle). milsymbol 2.x reads it (docs: "Number based SIDC").
	 */
	const UAV_SIDC = '10030100001103000000';
	/** milsymbol's size (px of its 100-unit octagon). */
	const SYMBOL_SIZE = 36;
	/** The airplane's 24-unit path inside the symbol, in milsymbol units (about 60 of the frame's 110). */
	const SYMBOL_ICON_SCALE = 3;
	/** The speed vector is as long as the way flown in this time (also the predicted zone check's horizon). */
	const VECTOR_SECONDS = 30;
	/** Below this ground speed (m/s) no vector is drawn. */
	const VECTOR_MIN_SPEED_MS = 1;
	const SYMBOLOGY_KEY = 'otonom.symbology';
	const SYMBOLOGIES = ['military', 'simple'];
	const M_PER_DEG_LAT = 111_195;

	const LINK_LABELS = {
		ONLINE: 'Çevrimiçi',
		STALE: 'Gecikmeli',
		LOST: 'Bağlantı kayıp',
	};

	/** STALE and LOST data is old: shown faded, with its age. */
	/** The same three by the replay's own time (state.replay). */
	const REPLAY_LINK_LABELS = {
		ONLINE: 'Kayıt',
		STALE: 'Gecikmeli',
		LOST: 'Veri yok',
	};
	const linkLabel = (state) => (state.outside ? 'Operasyonda değil'
		: (state.replay ? REPLAY_LINK_LABELS : LINK_LABELS)[state.linkStatus] ?? state.linkStatus);

	const isStale = (state) => state.linkStatus !== 'ONLINE';
	/** How much a stale drone's trail and vector fade; --stale-opacity of map.css does the rest. */
	const STALE_OPACITY = 0.5;

	// --- Alarm settings ------------------------------------------------------------

	const ALARM_TYPE_LABELS = {
		LINK: 'Bağlantı',
		LOW_BATTERY: 'Düşük batarya',
		GPS_DEGRADED: 'GPS zayıf',
		LOW_ALTITUDE: 'Düşük irtifa',
		GEOFENCE_VIOLATION: 'Yasak bölge ihlali',
		GEOFENCE_PREDICTED: 'Yasak bölgeye yaklaşıyor',
		FENCE_BREACH: 'Otopilot koruması devrede',
		TERRAIN_CLEARANCE: 'Araziye yakın',
		ROUTE_DEVIATION: 'Rotadan sapma',
		BINGO: 'Dönüş enerjisi (bingo)',
		HOME_UNREACHABLE: 'Eve ulaşamaz',
		COLLISION_RISK: 'Çarpışma riski',
		GPS_SPOOFING: 'GPS sahteciliği',
	};
	const ALARM_SEVERITY_LABELS = {
		CRITICAL: 'Kritik',
		WARNING: 'Uyarı',
	};
	/** The API's maximum; there are normally far fewer active alarms. */
	const ALARM_FETCH_LIMIT = 500;
	const ALARM_DURATION_REFRESH_MS = 1000;
	/** otonom.alarm.battery-warning-percent / -critical-percent, for the color of the card's battery bar. */
	const BATTERY_WARNING_PERCENT = 30;
	const BATTERY_CRITICAL_PERCENT = 15;
	/** MAVLink GPS_FIX_TYPE. */
	const GPS_FIX_LABELS = ['GPS yok', 'Fix yok', '2D', '3D', 'DGPS', 'RTK float', 'RTK fixed', 'Statik', 'PPP'];

	// Airplane pointing north, so rotating by heading turns it clockwise from north.
	const PLANE_PATH = 'M12 1.5 L13.6 8.5 L22 13 L22 15.2 L13.6 12.6 L13.1 18.3 L16 20.4 L16 22 '
		+ 'L12 20.9 L8 22 L8 20.4 L10.9 18.3 L10.4 12.6 L2 15.2 L2 13 L10.4 8.5 Z';

	const map = L.map('map').setView(CENTER, ZOOM);
	/** Speed vectors: above the trails (overlay pane), below the symbols (marker pane). */
	map.createPane('vectors').style.zIndex = 450;

	const OSM_COPYRIGHT = '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> katkıda bulunanlar';
	/**
	 * OpenStreetMap tiles under the theme's CSS filter (.base-tiles, --tile-filter in map.css). CARTO
	 * Dark Matter needs an API key now (without one every tile carries an "API KEY REQUIRED" watermark).
	 * The filter follows the theme by itself; the layer is never rebuilt.
	 */
	L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
		maxZoom: 19,
		className: 'base-tiles',
		attribution: OSM_COPYRIGHT,
	}).addTo(map).bringToBack();
	window.OtonomTheme.onChange(() => {
		renderFenceLayer();
		geofences.restyle();
		symbolCache.clear();
		redrawMarkers();
		drones.forEach((entry) => updateImpact(entry));
		renderConflicts();
	});

	/**
	 * What the map, the list and the card show: the live state, or a replay. All of a source's layers are under its
	 * root, which is on the map only while the source is the view; layers off the map can still be updated.
	 */
	function createSource(replay, listEl) {
		const root = L.layerGroup();
		const layer = () => L.layerGroup().addTo(root);
		return {
			replay,
			root,
			listEl,
			/**
			 * droneId -> { source, state, marker, vector, impact, symbolKey, segments, listItem }. segments are the live
			 * trail's pieces, oldest first: { line, points, startedAt }, points being { latLng, time }. A replayed drone
			 * has path, trail, route and home instead (see enterReplay).
			 */
			drones: new Map(),
			/** alarmId -> alarm (AlarmDto; in a replay those active at its playhead); active alarms only. */
			alarms: new Map(),
			/** alarmId -> { line, label, dash1, dash2, mark } on conflictLayer. */
			conflictDrawings: new Map(),
			/** What drawConflicts drew last, for the 3D view: { conflict, severity, nowMs }. */
			conflictsShown: [],
			/**
			 * All trail pieces, so they can be shown or hidden together. They are in Leaflet's overlay pane, below the
			 * marker pane, so plane icons and their labels always stay above the trails.
			 */
			trailLayer: layer(),
			/** A replay's planned routes and homes. */
			routeLayer: layer(),
			/** Speed vectors of the drones. */
			vectorLayer: layer(),
			/**
			 * Collision warnings between two drones, only of pairs with an active COLLISION_RISK alarm; nothing otherwise
			 * (DESIGN.md 1.1). Per pair: a line between the drones, and (live only) before the closest approach dashed lines
			 * to the predicted positions and a hollow diamond between them.
			 */
			conflictLayer: layer(),
			markerLayer: layer(),
		};
	}

	const live = createSource(false, document.querySelector('.drone-list:not(.replay-list)'));
	const replayed = createSource(true, document.querySelector('.replay-list'));
	live.root.addTo(map);
	/** The source on the screen. */
	let view = live;
	/** The live drones; commands, missions and operations always go by these. */
	const { drones } = live;

	/**
	 * Estimated impact points (core: returnBattery.impactPoint), only of drones that cannot make it home; nothing
	 * otherwise (DESIGN.md 1.1). Per drone: a --crit dashed line from the drone, the uncertainty circle and an X.
	 * Not recorded, so a replay has none.
	 */
	const impactLayer = L.layerGroup().addTo(live.root);
	/** GOTO targets, their routes and previews. */
	const targetLayer = L.layerGroup().addTo(live.root);
	const IMPACT_ICON = L.divIcon({
		className: 'impact-mark',
		html: '<svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true"><path d="M3 3 L13 13 M13 3 L3 13"/></svg>',
		iconSize: [16, 16],
		iconAnchor: [8, 8],
	});
	const conflictIcon = (severity) => L.divIcon({
		className: `conflict-mark ${severity === 'CRITICAL' ? 'crit' : 'warn'}`,
		html: '<svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true"><path d="M8 1.5 L14.5 8 L8 14.5 L1.5 8 Z"/></svg>',
		iconSize: [16, 16],
		iconAnchor: [8, 8],
	});
	const CONFLICT_ICONS = { CRITICAL: conflictIcon('CRITICAL'), WARNING: conflictIcon('WARNING') };
	/** An invisible anchor for the label in the middle of a pair's line. */
	const CONFLICT_ANCHOR_ICON = L.divIcon({ className: 'conflict-anchor', html: '', iconSize: [0, 0] });
	/** The latest /topic/conflicts list, and when it came. */
	let conflicts = [];
	let conflictsById = new Map();
	let conflictsAt = 0;
	/** Without a message this long while a pair is listed, the feed counts as lost: no seconds, no drawing. */
	const CONFLICT_FEED_TIMEOUT_MS = 3000;
	const CONFLICT_FETCH_LIMIT = 100;
	let stompConnected = false;

	// Panning or zooming may move an impact label under the selected drone's card, or out from under it.
	map.on('moveend', () => drones.forEach((entry) => placeImpactLabel(entry)));

	/** Set once the drawers are set up (missions.js renders into the "Görevler" drawer). */
	let missions = null;
	/** Set right after missions (operations.js renders into the "Operasyonlar" drawer). */
	let operations = null;
	/** Set last (replay.js: the time bar and the replay's data). */
	let replay = null;
	/** Set after replay (view3d.js: the 3D view of the same drones). */
	let view3d = null;
	/** Zones are drawn on the 2D map only; a GOTO target or waypoint is picked in 3D too, when its terrain can be read. */
	const zoneDrawBlock = () => (view3d?.isOpen() ? "Bölge çizimi 2D'de yapılır (V)" : null);
	const groundPickBlock = () => view3d?.pickBlock() ?? null;
	const focusPlaces = (corners) => view3d?.focusPlaces(corners) ?? false;

	const geofences = window.OtonomGeofences.attach(map, {
		// A click on a zone picks the GOTO target, or adds a mission waypoint, instead of opening the zone's panel.
		isMapBusy: () => pickingTarget || Boolean(missions?.isEditing()),
		onDrawStart: () => {
			cancelPendingCommand();
			queueMicrotask(() => view3d?.refreshBlock());
		},
		onDrawEnd: () => view3d?.refreshBlock(),
		drawBlock: zoneDrawBlock,
		focusPlaces,
		controlEl: document.querySelector('.zone-body'),
		obscuredLeftPx: () => window.OtonomLayout.coveredLeftPx(map.getContainer()),
		// The zones go to the autopilots, whose live state is off the screen during a replay.
		editBlock: () => Auth.need('YONETICI')
			?? (replay?.isOpen() ? 'Tekrar modunda bölge değiştirilemez — CANLIYA DÖN' : null),
	});
	let trailDurationMs = DEFAULT_TRAIL_DURATION_MS;

	// --- Onboard fence state -------------------------------------------------------

	/** droneId -> FenceStatusDto of GET /api/drones/{id}/fence and /topic/fence. */
	const fenceStatuses = new Map();
	/** The selected drone's onboard polygons; thin, dashed and dark, so they read apart from the zones. */
	const fenceLayer = L.layerGroup();
	const FENCE_STYLE = { weight: 1.5, opacity: 0.9, dashArray: '4 4', fill: false };
	/** The line color follows the theme (--fence-line of map.css): dark on the light map, light on the dark one. */
	const fenceStyle = () => ({
		...FENCE_STYLE,
		color: Ui.color('--fence-line'),
	});
	let fenceVisible = false;

	/** alarmId -> alarm (AlarmDto); active alarms only. */
	const { alarms } = live;
	/**
	 * Ids of alarms known to be cleared. An event sent concurrently with the
	 * clearing (for example an acknowledgement) may arrive after it and must not
	 * bring the alarm back.
	 */
	const clearedAlarmIds = new Set();
	/**
	 * Cleared collision alarms that were CRITICAL and are not acknowledged yet: they stay in the stack, faded and
	 * marked "GEÇTİ", until the operator acknowledges them (Conflict.latchesOnClear; decision 4 of
	 * docs/design/carpisma-uyarisi.md). Not counted as active anywhere else.
	 */
	const latchedAlarms = new Map();
	/** Ids of the alarms this page has seen CRITICAL: one that fell back to WARNING before clearing still latches. */
	const criticalSeenIds = new Set();

	// --- Command state -------------------------------------------------------------

	const Commands = window.OtonomCommands;
	const GOTO_DEFAULT_ALT_M = 100;
	/** GOTO altitude limit of the core (CommandValidator.GOTO_MAX_ALT): a raised GOTO stops there. */
	const GOTO_MAX_ALT_M = 500;
	const TOAST_ACCEPTED_MS = 5000;
	const TOAST_FAILED_MS = 10000;
	/** DESIGN.md 5; an operation change with a refused drone stays as long as a refused command. */
	const TOAST_OPERATION_MS = 4000;
	/** A refused command's detail (e.g. the PreArm reasons of a refused takeoff) needs time to be read. */
	const TOAST_REJECTED_MS = 20000;
	/** A PENDING toast normally turns final within 12 s (the core's timeout); this is a safety net. */
	const TOAST_PENDING_MS = 20000;
	const COMMAND_STATUS_MEMORY = 200;
	/**
	 * Which command a drone can take now, its status line and its main button all come from the
	 * core's live state (flightPhase, availableCommands, statusText, primaryCommand: FlightPhaseResolver
	 * and CommandRules); the page works none of them out itself.
	 */
	const GROUND_PHASES = new Set(['GROUND_SAFE', 'GROUND_ARMED']);
	/** TAKEOFF limits and default, as in CommandValidator. */
	const TAKEOFF_DEFAULT_ALT_M = 60;
	const TAKEOFF_MIN_ALT_M = 30;
	const TAKEOFF_MAX_ALT_M = 300;

	let selectedDroneId = null;
	/** The command waiting for a GOTO point or for the confirm box: { type, droneId, params?, marker? }. */
	let pendingCommand = null;
	let pickingTarget = false;
	/** A drone this close (m) to its GOTO target has reached it: target and route leave the map. */
	const ARRIVAL_RADIUS_M = 100;
	/** droneId -> { marker, line, commandId, path } of the drone's last GOTO target and its route; path has the altitudes. */
	const gotoTargets = new Map();
	// Elements of the selected drone card's command bar, set by setupCommandControls() while
	// the card is built, which happens before the Commands section below runs.
	let commandTargetEl;
	let commandButtons = [];
	let commandHintEl;
	let takeoffAltEl;
	let takeoffButtonEl;
	let confirmEl;
	let confirmTextEl;
	let confirmYesEl;
	/** The check before a command: warning lines and "+30 m irtifayla gönder" (carpisma-uyarisi.md 3.7). */
	let confirmWarningsEl;
	let confirmRaiseEl;

	// --- Page layout (layout.js): drawers, layers, selected drone card ----------------------

	const Layout = window.OtonomLayout;
	const connectionEl = document.querySelector('.topbar .connection');
	const fleetSummaryEl = document.querySelector('.fleet-summary');
	const cardEl = document.querySelector('.drone-card');
	/** Elements of the selected drone's card, set by setupDroneCard(). */
	const card = {};

	/** Compass tape: px per degree, and the range of marks drawn (the visible heading ±120° always fits). */
	const COMPASS_PX_PER_DEG = 3;
	const COMPASS_FROM_DEG = -180;
	const COMPASS_TO_DEG = 540;
	const CARDINALS = { 0: 'N', 90: 'E', 180: 'S', 270: 'W' };
	/** Attitude indicator: px per degree of pitch; the horizon stays inside the instrument within ±PITCH_LIMIT. */
	const ADI_PX_PER_DEG = 1.6;
	const ADI_PITCH_LIMIT_DEG = 40;
	/** A replayed drone's values that telemetry storage does not have. */
	const NOT_RECORDED = 'Tekrarda yok: bu değer kaydedilmiyor';
	const REPLAY_ROUTE_LABELS = { MISSION_UPLOAD: 'Görev', ROUTE: 'Rota', GOTO: 'Noktaya git' };
	/** Climb rates smaller than this (m/s) count as level. */
	const LEVEL_CLIMB_MS = 0.2;

	/** "military" (APP-6 symbols) or "simple" (airplane icon); kept in localStorage. */
	let symbology = readSymbology();

	setupLayerControls();
	setupDroneCard();

	function readSymbology() {
		if (!window.ms) {
			return 'simple'; // the symbol library did not load
		}
		try {
			const value = localStorage.getItem(SYMBOLOGY_KEY);
			return SYMBOLOGIES.includes(value) ? value : 'military';
		} catch {
			// Storage may be unavailable (private mode, blocked site data).
			return 'military';
		}
	}

	function setSymbology(value) {
		if (!SYMBOLOGIES.includes(value) || value === symbology || (value === 'military' && !window.ms)) {
			return;
		}
		symbology = value;
		try {
			localStorage.setItem(SYMBOLOGY_KEY, value);
		} catch {
			// See readSymbology().
		}
		renderSymbologyChoice();
		redrawMarkers();
	}

	/** Every symbol anew: the theme or the symbology changed, or a source came back on the map (new elements). */
	function redrawMarkers() {
		view.drones.forEach((entry) => {
			if (entry.marker) {
				entry.symbolKey = null;
				updateMarker(entry);
			}
		});
	}

	function renderSymbologyChoice() {
		document.querySelectorAll('[data-symbology-choice]').forEach((button) => {
			button.setAttribute('aria-checked', String(button.dataset.symbologyChoice === symbology));
		});
	}

	/** "Katmanlar" drawer: symbols, trails and onboard fences (the theme buttons belong to layout.js). */
	function setupLayerControls() {
		document.querySelectorAll('[data-symbology-choice]').forEach((button) => {
			if (button.dataset.symbologyChoice === 'military' && !window.ms) {
				button.disabled = true;
				button.title = 'Semboloji kütüphanesi (milsymbol) yüklenemedi; basit ikon kullanılıyor';
			}
			button.addEventListener('click', () => setSymbology(button.dataset.symbologyChoice));
		});
		renderSymbologyChoice();
		const durationEl = document.querySelector('.trail-duration');
		durationEl.innerHTML = TRAIL_DURATIONS
			.map((d) => `<option value="${d.ms}"${d.ms === DEFAULT_TRAIL_DURATION_MS ? ' selected' : ''}>${d.label}</option>`)
			.join('');
		durationEl.addEventListener('change', (event) => {
			trailDurationMs = Number(event.target.value);
			pruneAllTrails();
			if (view.replay) {
				showReplayFrame(replay.session(), true);
			}
		});
		document.querySelector('.trail-visible').addEventListener('change', (event) => {
			[live, replayed].forEach((source) => {
				if (event.target.checked) {
					source.root.addLayer(source.trailLayer);
				} else {
					source.root.removeLayer(source.trailLayer);
				}
			});
		});
		document.querySelector('.trail-clear').addEventListener('click', clearAllTrails);
		document.querySelector('.fence-visible').addEventListener('change', (event) => {
			fenceVisible = event.target.checked;
			renderFenceLayer();
		});
	}

	function icon(name) {
		return `<svg class="icon" aria-hidden="true"><use href="#i-${name}"/></svg>`;
	}

	/** One command button of the card: icon and short verb; the full name is the tooltip while it is enabled. */
	function commandButton(type, iconName, text, title, cls = '') {
		return `<button type="button" class="cmd ghost ${cls}" data-command="${type}" data-title="${title}">`
			+ `${icon(iconName)}<span>${Ui.upper(text)}</span></button>`;
	}

	// --- Flight instruments of the card ------------------------------------------------------

	/** The tape's marks: a tick every 10°, a longer one with a label every 30°, N/E/S/W at the cardinals. */
	function compassMarks() {
		const parts = [];
		for (let deg = COMPASS_FROM_DEG; deg <= COMPASS_TO_DEG; deg += 10) {
			const x = deg * COMPASS_PX_PER_DEG;
			const norm = ((deg % 360) + 360) % 360;
			const major = norm % 30 === 0;
			parts.push(`<span class="compass-tick${major ? ' major' : ''}" style="left:${x}px"></span>`);
			if (major) {
				const cardinal = CARDINALS[norm];
				parts.push(`<span class="compass-text${cardinal ? ' cardinal' : ''}" style="left:${x}px">`
					+ `${cardinal ?? String(norm).padStart(3, '0')}</span>`);
			}
		}
		return parts.join('');
	}

	/** A plain two-tone attitude indicator (96 px): sky, ground, horizon, pitch ladder, fixed aircraft mark. */
	function attitudeSvg() {
		const ladder = [-20, -10, 10, 20].map((deg) => {
			const y = -deg * ADI_PX_PER_DEG;
			const half = Math.abs(deg) === 10 ? 10 : 15;
			return `<line class="ladder" x1="${-half}" y1="${y}" x2="${half}" y2="${y}"/>`;
		}).join('');
		const rollTicks = [-60, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60].map((deg) => {
			const inner = deg % 30 === 0 ? 39 : 42;
			return `<line class="roll-scale" x1="0" y1="${-inner}" x2="0" y2="-46" transform="rotate(${deg})"/>`;
		}).join('');
		return `<svg class="adi" viewBox="-48 -48 96 96" role="img" aria-label="Yapay ufuk">
				<defs><clipPath id="adi-clip"><circle r="46"/></clipPath></defs>
				<g clip-path="url(#adi-clip)">
					<g class="attitude">
						<rect class="sky" x="-150" y="-150" width="300" height="150"/>
						<rect class="ground" x="-150" y="0" width="300" height="150"/>
						<line class="horizon" x1="-150" y1="0" x2="150" y2="0"/>
						${ladder}
						<path class="roll-pointer" d="M0 -38 L-4 -31 H4 Z"/>
					</g>
				</g>
				<circle class="bezel" r="46"/>
				${rollTicks}
				<path class="aircraft" d="M-28 0 H-11 L-5 6 M28 0 H11 L5 6"/>
				<path class="aircraft-top" d="M-28 0 H-11 L-5 6 M28 0 H11 L5 6"/>
				<circle class="aircraft-dot" r="2"/>
			</svg>`;
	}

	/** The card floating at the bottom of the map: the selected drone's values and its commands. */
	function setupDroneCard() {
		cardEl.innerHTML = `
			<div class="compass" title="Yön">
				<div class="compass-strip">${compassMarks()}</div>
				<div class="compass-center"><span class="compass-readout num">---°</span></div>
			</div>
			<div class="card-main">
				<div class="card-head">
					<span class="card-swatch" title="İHA rengi (sembol, iz ve rota)"></span>
					<h2 class="card-name"></h2>
					<span class="pill mode-pill" title="Uçuş modu"></span>
					<span class="pill arm-pill"></span>
					<span class="pill gps-spoof-pill" hidden></span>
					<span class="pill warn sim-fault-pill" hidden></span>
					<span class="card-link"><span class="link-icon"></span><span class="link-text"></span></span>
					<span class="command-target" hidden></span>
					<span class="card-operation" hidden></span>
					<button type="button" class="icon-button card-close" title="Seçimi kaldır (Esc ile çekmece kapanır)"
						aria-label="Seçimi kaldır">${icon('close')}</button>
				</div>
				<div class="card-body">
					<div class="adi-wrap">${attitudeSvg()}<span class="adi-unknown" hidden>yönelim yok</span></div>
					<div class="big-value alt-box">
						<span class="label">İRTİFA</span>
						<span class="alt-row" data-row="agl"><span class="alt-ref">YER</span>
							<span class="value" data-field="agl"></span></span>
						<span class="alt-row" title="Kalkış (home) noktasına göre"><span class="alt-ref">KALKIŞ</span>
							<span class="value" data-field="alt"></span></span>
						<span class="alt-row rtl-row"><span class="alt-ref">RTL</span>
							<span class="value" data-field="rtl"></span></span>
						<span class="sub" title="Tırmanma hızı"><svg class="climb-arrow" viewBox="0 0 10 10" aria-hidden="true">
							<path d="M5 1 L9 8 H1 Z"/></svg><span data-field="climb"></span></span>
					</div>
					<div class="big-value">
						<span class="label">YER HIZI</span>
						<span class="value" data-field="speed"></span>
						<span class="sub">Hava <span data-field="airspeed"></span></span>
					</div>
					<dl class="card-tiles">
						<div class="tile"><dt>YÖN</dt><dd data-field="heading"></dd></div>
						<div class="tile"><dt>BATARYA</dt><dd><span class="battery-line"><span data-field="battery"></span>
							<span class="return-need" hidden></span></span>
							<span class="meter battery-meter"><span class="meter-fill"></span></span></dd></div>
						<div class="tile"><dt>GPS</dt><dd data-field="gps"></dd></div>
						<div class="tile"><dt>BAĞLANTI</dt><dd data-field="link"></dd></div>
						<div class="tile wide"><dt>OTOPİLOT BÖLGELERİ</dt><dd data-field="fence"></dd></div>
					</dl>
				</div>
				<div class="card-conflict" hidden></div>
				<div class="card-mission" hidden>
					<div class="mission-line"></div>
					<span class="meter progress-meter"><span class="meter-fill"></span></span>
				</div>
				<div class="command-hint" hidden>Hedef için haritaya tıklayın · Esc: iptal</div>
				<div class="command-confirm" hidden>
					<div class="text"></div>
					<div class="conflict-warnings" hidden></div>
					<div class="confirm-actions">
						<button type="button" class="confirm-yes primary">GÖNDER</button>
						<button type="button" class="confirm-raise" hidden></button>
						<button type="button" class="confirm-no ghost">VAZGEÇ</button>
					</div>
				</div>
				<div class="command-bar">
					<div class="takeoff-group">
						${commandButton('TAKEOFF', 'takeoff', 'Havalan', 'Havalan', 'takeoff-button')}
						<label class="takeoff-alt" title="Kalkış irtifası, eve göre (${TAKEOFF_MIN_ALT_M}-${TAKEOFF_MAX_ALT_M} m)">
							<input type="number" min="${TAKEOFF_MIN_ALT_M}" max="${TAKEOFF_MAX_ALT_M}" step="1"
								value="${TAKEOFF_DEFAULT_ALT_M}" inputmode="numeric" aria-label="Kalkış irtifası">
							<span>m</span>
						</label>
					</div>
					${commandButton('RESUME_MISSION', 'play', 'Görev', 'Göreve devam')}
					${commandButton('LOITER', 'pause', 'Bekle', 'Bekle')}
					${commandButton('GOTO', 'target', 'Noktaya git', 'Noktaya git')}
					${commandButton('RTL', 'home', 'Eve dön', 'Eve dön')}
					${commandButton('LAND', 'land', 'İniş', 'İniş yap')}
					${commandButton('DISARM', 'power', 'Motoru kapat', 'Motoru kapat')}
				</div>
			</div>`;
		card.name = cardEl.querySelector('.card-name');
		card.mode = cardEl.querySelector('.mode-pill');
		card.arm = cardEl.querySelector('.arm-pill');
		card.simFault = cardEl.querySelector('.sim-fault-pill');
		card.gpsSpoof = cardEl.querySelector('.gps-spoof-pill');
		card.linkIcon = cardEl.querySelector('.card-link .link-icon');
		card.linkText = cardEl.querySelector('.card-link .link-text');
		card.compassStrip = cardEl.querySelector('.compass-strip');
		card.compassReadout = cardEl.querySelector('.compass-readout');
		card.adi = cardEl.querySelector('.adi');
		card.attitude = cardEl.querySelector('.adi .attitude');
		card.adiUnknown = cardEl.querySelector('.adi-unknown');
		card.climbArrow = cardEl.querySelector('.climb-arrow');
		card.aglRow = cardEl.querySelector('[data-row="agl"]');
		card.rtlRow = cardEl.querySelector('.rtl-row');
		card.fields = Object.fromEntries([...cardEl.querySelectorAll('[data-field]')]
			.map((element) => [element.dataset.field, element]));
		card.batteryMeter = cardEl.querySelector('.battery-meter');
		card.returnNeed = cardEl.querySelector('.return-need');
		card.mission = cardEl.querySelector('.card-mission');
		card.missionLine = cardEl.querySelector('.mission-line');
		card.operation = cardEl.querySelector('.card-operation');
		card.missionMeter = cardEl.querySelector('.card-mission .meter');
		card.conflict = cardEl.querySelector('.card-conflict');
		cardEl.querySelector('.card-close').addEventListener('click', () => selectDrone(null));
		setupCommandControls(cardEl);
	}

	/** The selected drone's card; hidden while no drone is selected. */
	function renderDroneCard() {
		const entry = view.drones.get(selectedDroneId);
		cardEl.hidden = !entry;
		document.body.classList.toggle('has-card', Boolean(entry));
		if (!entry) {
			return;
		}
		const { state } = entry;
		const stale = isStale(state);
		cardEl.style.setProperty('--drone-color', droneColor(state.droneId));
		cardEl.classList.toggle('is-stale', stale);
		card.name.textContent = label(state.droneId);
		card.mode.textContent = state.status?.mode ?? '—';

		const armed = state.status?.armed;
		card.arm.textContent = armed == null ? 'ARM ?' : (armed ? 'ARMED' : 'SAFE');
		card.arm.className = `pill arm-pill${armed ? ' crit' : ''}`;
		card.arm.title = armed == null ? 'Motorların durumu bilinmiyor' : (armed ? 'Motorlar açık' : 'Motorlar kapalı');
		renderGpsSpoofBadge(card.gpsSpoof, state.gpsSpoofing);
		renderSimFaultBadge(card.simFault, state.simFaults);

		const ageS = state.ageMs / 1000;
		Ui.setStatusIcon(card.linkIcon, linkKind(state), linkLabel(state));
		card.linkText.textContent = staleText(state);

		renderInstruments(state);

		const percent = state.battery?.percent;
		// The fence state is the live one, and not recorded.
		const fence = state.replay ? null : fenceStatuses.get(state.droneId);
		setFieldHtml('alt', Ui.numHtml(state.position?.altRel, 0, 'm'));
		const terrain = state.terrain;
		const agl = terrain?.terrainStatus === 'OK' ? terrain.agl : null;
		setFieldHtml('agl', Ui.numHtml(agl, 0, 'm'));
		card.aglRow.title = state.replay ? NOT_RECORDED : terrainReason(terrain);
		const rtl = state.replay ? replay.session()?.homeAt(state.droneId)?.rtlAltitudeM ?? null : rtlAltitudeOf(state);
		setFieldHtml('rtl', rtl === null ? 'bilinmiyor' : Ui.numHtml(rtl, 0, 'm'));
		card.rtlRow.classList.toggle('unknown', rtl === null);
		card.rtlRow.title = rtl === null ? 'RTL irtifası bilinmiyor' : 'Eve dönüş (RTL) irtifası, kalkış noktasına göre';
		setFieldHtml('speed', Ui.numHtml(state.velocity?.groundSpeed, 1, 'm/s'));
		setFieldHtml('airspeed', Ui.numHtml(state.velocity?.airSpeed, 1, 'm/s'));
		setFieldHtml('climb', Ui.numHtml(state.velocity?.climbRate, 1, 'm/s'));
		const heading = state.position?.heading;
		setFieldHtml('heading', heading == null ? Ui.numHtml(null)
			: `<span class="num">${String(Math.round(heading) % 360).padStart(3, '0')}°</span>`);
		setFieldHtml('battery', percent == null ? Ui.numHtml(null) : `<span class="num">%${percent}</span>`);
		setFieldHtml('gps', gpsHtml(state.gps));
		setFieldHtml('link', state.ageMs == null ? Ui.numHtml(null) : stale
			? `<span class="num">${formatAge(state.ageMs)}</span> önce`
			: `<span class="num">${Ui.formatNumber(ageS, 1)}</span><span class="unit">sn</span>`);
		setField('fence', fenceText(fence));
		if (state.replay) {
			card.fields.fence.title = NOT_RECORDED;
		}
		card.fields.gps.title = state.replay ? NOT_RECORDED : '';
		card.fields.airspeed.title = state.replay ? NOT_RECORDED : '';
		card.fields.fence.classList.toggle('crit-text', fence?.status === 'FAILED');

		renderConflictLine();
		renderReturnNeed(state.returnBattery);
		card.batteryMeter.hidden = percent == null;
		card.batteryMeter.className = `meter battery-meter ${batteryLevel(percent)}`;
		card.batteryMeter.firstElementChild.style.width = `${Math.max(0, Math.min(100, percent ?? 0))}%`;

		if (state.replay) {
			// The strip above the map names the operation; its progress is not recorded, only the item flown to.
			card.operation.hidden = true;
			renderReplayRouteLine(state);
			return;
		}
		const mission = missions.progress(state);
		const operation = operations?.operationOf(state.droneId) ?? null;
		card.mission.hidden = !mission;
		card.operation.hidden = !operation;
		if (operation) {
			card.operation.textContent = `Operasyon: ${operation.name}${operation.status === 'PAUSED' ? ' (duraklatıldı)' : ''}`;
			card.operation.title = card.operation.textContent;
		}
		if (mission) {
			card.missionMeter.hidden = mission.fraction == null;
			const parts = mission.launch ? [`<span class="muted">${Ui.escapeHtml(mission.launch)}</span>`]
				: missions.progressParts(mission);
			// How far the drone is from the planned line of the leg it flies (core: missionDeviation).
			const deviation = state.missionDeviation;
			// Only while it flies the mission's legs (not before the first waypoint, nor once done or stopped).
			if (deviation != null && !mission.launch && (mission.phase ?? 'ACTIVE') === 'ACTIVE') {
				parts.push(`<span title="İHA'nın uçtuğu bacağın planlanan çizgisine uzaklığı">Sapma `
					+ `<span class="num">${Math.round(deviation)}</span><span class="unit">m</span></span>`);
			}
			const html = [`<span class="mission-title">${Ui.escapeHtml(mission.name)}</span>`, ...parts]
				.join('<span class="sep">·</span>');
			if (card.missionLine.innerHTML !== html) {
				card.missionLine.innerHTML = html;
			}
			card.missionMeter.firstElementChild.style.width = `${Math.round((mission.fraction ?? 0) * 100)}%`;
		}
	}

	/** "Görev · 4/12 nokta": the planned route the replayed drone flies, from the command that gave it. */
	function renderReplayRouteLine(state) {
		const route = replay.session()?.routeAt(state.droneId) ?? null;
		card.mission.hidden = route === null;
		if (route === null) {
			return;
		}
		card.missionMeter.hidden = true;
		const count = route.waypoints.length;
		const seq = state.status?.missionSeq;
		const point = route.type !== 'GOTO' && seq >= 1 && seq <= count ? `${seq}/${count}` : String(count);
		setHtml(card.missionLine, `<span class="mission-title">${Ui.escapeHtml(REPLAY_ROUTE_LABELS[route.type] ?? 'Rota')}</span>`
			+ `<span class="sep">·</span><span><span class="num">${point}</span><span class="unit">nokta</span></span>`);
	}

	/** Why the height above the ground is shown or missing (the tooltip of "YER"). */
	function terrainReason(terrain) {
		switch (terrain?.terrainStatus) {
			case 'OK':
				return 'Yerden yükseklik: otopilotun arazi verisine göre (TERRAIN_REPORT)';
			case 'PENDING':
				return 'Arazi verisi yükleniyor: otopilot hâlâ arazi bloklarını bekliyor (TERRAIN_REPORT pending > 0)';
			case 'UNAVAILABLE':
				return 'Arazi verisi yok: otopilot TERRAIN_REPORT göndermiyor (TERRAIN_ENABLE kapalı ya da arazi dosyası yok)';
			default:
				return 'Arazi verisi yok: kenar adaptörü bu alanı göndermiyor (eski sürüm)';
		}
	}

	/** Compass tape, attitude indicator and climb arrow. */
	function renderInstruments(state) {
		const heading = state.position?.heading;
		card.compassStrip.style.transform = `translateX(${-(heading ?? 0) * COMPASS_PX_PER_DEG}px)`;
		card.compassReadout.textContent = heading == null ? '---°' : `${String(Math.round(heading) % 360).padStart(3, '0')}°`;

		const roll = state.attitude?.roll;
		const pitch = state.attitude?.pitch;
		const known = roll != null && pitch != null;
		card.adi.classList.toggle('unknown', !known);
		card.adiUnknown.hidden = known;
		const clampedPitch = Math.max(-ADI_PITCH_LIMIT_DEG, Math.min(ADI_PITCH_LIMIT_DEG, pitch ?? 0));
		// Roll right (positive) turns the horizon left; nose up (positive) moves it down.
		card.attitude.style.transform = `rotate(${-(roll ?? 0)}deg) translate(0px, ${clampedPitch * ADI_PX_PER_DEG}px)`;
		card.adi.setAttribute('aria-label', known
			? `Yapay ufuk: yatış ${Ui.formatNumber(roll, 0)}°, yunuslama ${Ui.formatNumber(pitch, 0)}°`
			: 'Yapay ufuk: yönelim bilinmiyor');

		const climb = state.velocity?.climbRate;
		const level = climb == null || Math.abs(climb) < LEVEL_CLIMB_MS;
		card.climbArrow.style.visibility = level ? 'hidden' : 'visible';
		card.climbArrow.style.transform = climb < 0 ? 'rotate(180deg)' : '';
	}

	/** The value as text (also the tooltip, since a long one is cut off). */
	function setField(name, value) {
		card.fields[name].textContent = value ?? '—';
		card.fields[name].title = value ?? '';
	}

	/**
	 * Trusted markup built from numbers (Ui.numHtml), in one span so a value never breaks into the
	 * lines of its tile; only rewritten when it changed.
	 */
	function setFieldHtml(name, html) {
		const wrapped = `<span class="v">${html}</span>`;
		if (card.fields[name].innerHTML !== wrapped) {
			card.fields[name].innerHTML = wrapped;
		}
	}

	/**
	 * "Dönüş: %18", the battery needed to fly home and land (core: returnBattery, only in the air): neutral,
	 * --warn while bingo approaches (WARNING), --crit at bingo (CRITICAL). "EVE ULAŞAMAZ" (--crit) instead when
	 * the need is clearly above the remaining battery (unreachable). Hidden when the core sends none.
	 */
	function renderReturnNeed(need) {
		const element = card.returnNeed;
		element.hidden = need == null;
		if (need == null) {
			return;
		}
		const html = need.unreachable ? 'EVE ULAŞAMAZ'
			: `Dönüş: <span class="num">%${need.requiredPercent}</span>`;
		if (element.innerHTML !== html) {
			element.innerHTML = html;
		}
		element.className = `return-need${need.unreachable ? ' crit-text unreachable'
			: (need.level === 'CRITICAL' ? ' crit-text' : (need.level === 'WARNING' ? ' warn-text' : ''))}`;
		const km = Ui.formatNumber(need.distanceM / 1000, 1);
		const consumption = Ui.formatNumber(need.consumptionPerMin, 1);
		element.title = (need.unreachable ? 'EVE ULAŞAMAZ · ' : '') + `Eve dönüp inmek için gereken batarya: %${need.requiredPercent} (${km} km düz çizgi, `
			+ `tüketim %${consumption}/dk, ${need.consumptionMeasured ? 'bu uçuşta ölçülen' : 'varsayılan'}; `
			+ 'iniş ve güvenlik payı dahil)'
			+ (need.unreachable ? ' · Kalan batarya yetmiyor, İHA eve ulaşamaz; nereye ineceğine operatör karar '
				+ 'vermeli (otomatik eylem yok)' : '')
			+ (Impact.impactOf({ returnBattery: need }) ? ` · ${Impact.title(need.impactPoint)}` : '')
			+ (!need.unreachable && need.level === 'WARNING' ? ' · Bingo yaklaşıyor' : '')
			+ (!need.unreachable && need.level === 'CRITICAL' ? ' · Bingo: eve dönülmeli' : '');
	}

	/**
	 * "SİM ARIZASI: BOŞALTMA" (--warn badge) on the card and the list row while a simulator fault is on; hidden
	 * otherwise, and always outside the sim profile (the core sends no simFaults there).
	 */
	function renderSimFaultBadge(element, simFaults) {
		const text = SimFaultLogic.badgeText(simFaults, Ui.upper);
		element.hidden = text == null;
		if (text != null && element.textContent !== text) {
			element.textContent = text;
		}
		element.title = SimFaultLogic.badgeTitle(simFaults);
	}

	/**
	 * "GPS ŞÜPHELİ" (--warn) or "GPS SAHTECİLİĞİ" (--crit) on the card and the list row while the core sees GPS spoofing
	 * symptoms (live state gpsSpoofing), the symptoms with their values in the tooltip; hidden otherwise.
	 */
	function renderGpsSpoofBadge(element, gpsSpoofing) {
		const view = GpsSpoof.badge(gpsSpoofing, Ui.upper);
		element.hidden = view == null;
		element.classList.toggle('warn', view?.kind === 'warn');
		element.classList.toggle('crit', view?.kind === 'crit');
		element.title = view?.title ?? '';
		if (view != null && element.textContent !== view.text) {
			element.textContent = view.text;
		}
	}

	/** The alarm engine's thresholds (otonom.alarm.battery-*-percent), for the color of the battery bar. */
	function batteryLevel(percent) {
		if (percent == null) {
			return '';
		}
		if (percent <= BATTERY_CRITICAL_PERCENT) {
			return 'level-critical';
		}
		return percent <= BATTERY_WARNING_PERCENT ? 'level-warning' : 'level-ok';
	}

	/** "3D · 12 uydu". */
	function gpsHtml(gps) {
		if (gps?.fixType == null && gps?.satellites == null) {
			return Ui.numHtml(null);
		}
		const fix = gps.fixType == null ? '—' : (GPS_FIX_LABELS[gps.fixType] ?? String(gps.fixType));
		return `${Ui.escapeHtml(fix)} · <span class="num">${gps.satellites ?? '—'}</span><span class="unit">uydu</span>`;
	}

	/** "12 sn", "3 dk 05 sn": a stale value's age. */
	function formatAge(ms) {
		return formatDuration(Math.max(0, ms));
	}

	/** "Gecikmeli · son veri 6 sn önce"; the status alone while the data is fresh, or there never was any. */
	function staleText(state) {
		return isStale(state) && state.ageMs != null
			? `${linkLabel(state)} · son veri ${formatAge(state.ageMs)} önce` : linkLabel(state);
	}

	/** The status icon; a drone that is not in the replayed operation at the moment has no status. */
	function linkKind(state) {
		return state.outside ? 'off' : Ui.LINK_KINDS[state.linkStatus];
	}

	function updateFleetSummary() {
		const counts = { ONLINE: 0, STALE: 0, LOST: 0 };
		[...view.drones.values()].filter((entry) => !entry.state.outside).forEach((entry) => {
			counts[entry.state.linkStatus] = (counts[entry.state.linkStatus] ?? 0) + 1;
		});
		const html = view.drones.size === 0 ? '' : [
			['ONLINE', view.replay ? 'kayıt' : 'çevrimiçi'],
			['STALE', 'gecikmeli'],
			['LOST', view.replay ? 'veri yok' : 'kayıp'],
		].map(([status, text]) => `<span class="summary-item">${Ui.statusIcon(Ui.LINK_KINDS[status])}`
			+ `<span class="num">${counts[status]}</span> ${text}</span>`).join('');
		if (fleetSummaryEl.innerHTML !== html) {
			fleetSummaryEl.innerHTML = html;
		}
	}

	// --- Keys ----------------------------------------------------------------------------

	// 1-9 select the drones in list order (by number) and fly to them.
	document.addEventListener('keydown', (event) => {
		if (Layout.isTyping(event) || event.ctrlKey || event.metaKey || event.altKey || !/^[1-9]$/.test(event.key)) {
			return;
		}
		const droneId = [...view.drones.keys()].sort((a, b) => a - b)[Number(event.key) - 1];
		if (droneId != null) {
			selectDrone(droneId);
			focusDrone(droneId);
		}
	});

	// Space acknowledges the selected drone's first unacknowledged critical alarm, else the first one of the list.
	document.addEventListener('keydown', (event) => {
		if (event.code !== 'Space' || Layout.isTyping(event) || event.ctrlKey || event.metaKey || event.altKey) {
			return;
		}
		// Space on a focused button or link presses it; that stays as it is.
		if (event.target instanceof Element && event.target.closest('button, a, [role="radio"], [role="switch"], summary')) {
			return;
		}
		const alarm = spaceTargetAlarm();
		if (alarm) {
			event.preventDefault();
			acknowledgeAlarm(alarm.id);
		}
	});

	// Attached before the GOTO click handler below is registered, so a click that picks a GOTO
	// target (pickingTarget still true) never also adds a mission waypoint.
	missions = window.OtonomMissions.attach(map, document.querySelector('.mission-body'), {
		isMapBusy: () => pickingTarget || geofences.isDrawing(),
		onEditStart: () => {
			cancelPendingCommand();
			geofences.cancelDrawing();
			// The editor lives in the "Görevler" drawer.
			Layout.open('missions');
			queueMicrotask(() => view3d?.refreshBlock());
		},
		onEditEnd: () => view3d?.refreshBlock(),
		editBlock: () => Auth.need('OPERATOR'),
		is3d: () => view3d?.isOpen() ?? false,
		pointBlock: groundPickBlock,
		focusPlaces,
		drones: () => [...drones.values()].map((entry) => ({
			droneId: entry.state.droneId,
			label: label(entry.state.droneId),
			online: entry.state.linkStatus === 'ONLINE',
			onGround: GROUND_PHASES.has(entry.state.flightPhase),
			missionOutdated: entry.state.missionOutdated === true,
			flightPhase: entry.state.flightPhase ?? null,
		})),
		droneColor: (droneId) => droneColor(droneId),
		droneLabel: (droneId) => label(droneId),
		dronePosition: (droneId) => positionOf(drones.get(droneId)?.state ?? {}),
		droneState: (droneId) => drones.get(droneId)?.state ?? null,
		onCommand: (command) => handleCommandEvent(command),
		selectedDroneId: () => selectedDroneId,
		onLaunch: (launch) => {
			showLaunchToast(launch);
			if (launch.droneId === selectedDroneId) {
				renderDroneCard();
			}
		},
		onMissions: () => operations?.missionsChanged(),
		commandBlock: () => Auth.need('OPERATOR') ?? replay?.commandBlock() ?? null,
		obscuredRightPx: () => 0,
		obscuredLeftPx: () => Layout.coveredLeftPx(map.getContainer()),
	});

	/** operationId -> toast element of its last change */
	const operationToasts = new Map();
	operations = window.OtonomOperations.attach(document.querySelector('.operation-body'), {
		drones: () => [...drones.values()].map(({ state }) => ({
			droneId: state.droneId,
			label: label(state.droneId),
			online: state.linkStatus === 'ONLINE',
		})),
		droneColor: (droneId) => droneColor(droneId),
		droneLabel: (droneId) => label(droneId),
		missions: () => missions.list(),
		onChanged: () => renderDroneCard(),
		commandBlock: () => replay?.commandBlock() ?? null,
		replayedId: () => replay?.operationId() ?? null,
		startReplay: (operationId) => replay.start(operationId),
		onResult: ({ operationId, title, status, lines, rejected }) => {
			// The operation's earlier result is outdated, and still in its log.
			operationToasts.get(operationId)?.remove();
			operationToasts.set(operationId, showToast(rejected ? 'failed' : 'accepted', title, status,
				lines.join('\n'), rejected ? TOAST_REJECTED_MS : TOAST_OPERATION_MS));
		},
	});

	replay = window.OtonomReplay.attach({
		onEnter: enterReplay,
		onExit: leaveReplay,
		onFrame: showReplayFrame,
		onData: showReplayData,
		onMarker: focusReplayMarker,
		droneLabel: (droneId) => label(droneId),
		alarmTypeLabel: (type) => ALARM_TYPE_LABELS[type] ?? type,
	});

	/** The symbol of the 2D map as an image for the 3D view, drawn at twice its size to stay sharp. */
	function symbolImage(state) {
		const color = droneColor(state.droneId);
		const stale = isStale(state);
		if (symbology === 'military' && window.ms) {
			const { svg, anchor, width, key } = militarySymbol(color, stale);
			const height = Number(/ height="([\d.]+)"/.exec(svg)[1]);
			return {
				key: `military|${key}`,
				url: svgUrl(svg.replace(/ width="[\d.]+"/, ` width="${width * 2}"`).replace(/ height="[\d.]+"/, ` height="${height * 2}"`)),
				width, height, offsetX: width / 2 - anchor.x, offsetY: height / 2 - anchor.y, turns: false,
			};
		}
		const lost = state.linkStatus === 'LOST';
		const edge = Ui.color(lost ? '--text-3' : '--bg-0');
		return {
			key: `simple|${color}|${lost}|${edge}`,
			url: svgUrl('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="56" height="56">'
				+ `<path d="${PLANE_PATH}" fill="${lost ? Ui.color('--bg-2') : color}" stroke="${edge}" stroke-width="${lost ? 1.5 : 1}" `
				+ 'stroke-linejoin="round"/></svg>'),
			width: 28, height: 28, offsetX: 0, offsetY: 0, turns: true,
		};
	}

	/** RTL_ALTITUDE in metres above the home, or null: of the live state, else of the simulator's parameters. */
	const rtlAltitudeOf = (state) => state.status?.rtlAltitudeM ?? state.simFaults?.rtlAltitudeM ?? null;

	/** Grows when more of a replay's tracks arrived. */
	let replayDataVersion = 0;

	/** A drone of the view for the 3D view (hooks.entries of view3d.js). */
	function sceneEntry(entry) {
		const { state } = entry;
		if (!state.replay) {
			const point = Impact.impactOf(state);
			return { state, segments: entry.segments, home: state.home ?? null, rtlAltitudeM: rtlAltitudeOf(state),
				impact: point && { lat: point.lat, lon: point.lon, radiusM: point.radiusM,
					lines: state.droneId === selectedDroneId ? Impact.detailLines(point) : [Impact.label(point)] } };
		}
		const session = replay.session();
		const home = session?.homeAt(state.droneId) ?? null;
		return { state, home, rtlAltitudeM: home?.rtlAltitudeM ?? null, impact: null,
			start: home?.lat == null ? session?.startOf(state.droneId) ?? null : null,
			pieceKey: `${session?.time()}|${replayDataVersion}`,
			pieces: () => session?.trail(state.droneId, trailDurationMs) ?? [] };
	}

	/** The replayed drones' routes of the moment for the 3D view, as drawReplayRoute() draws them. */
	function replayRoutes() {
		const session = replay.session();
		return [...replayed.drones.values()].flatMap(({ state }) => {
			const route = state.outside ? null : session?.routeAt(state.droneId);
			if (!route) {
				return [];
			}
			const seq = state.status?.missionSeq ?? null;
			return [{ id: `replay-${state.droneId}`, key: `${route.commandId}|${route.from}|${seq}`, droneId: state.droneId,
				points: route.waypoints.map(([lat, lon, alt]) => ({ lat, lon, alt: alt ?? state.position?.altRel ?? 0 })),
				legs: ReplayLogic.routeLegs(route, seq), frame: route.altFrame, numbered: route.type !== 'GOTO' }];
		});
	}

	/** The route of a GOTO that waits for its confirmation, from the drone on. */
	function previewRoutes() {
		const { droneId, route, params } = pendingCommand ?? {};
		const { lat, lon, altRel } = drones.get(droneId)?.state.position ?? {};
		if (!route || lat == null || altRel == null) {
			return [];
		}
		const points = [{ lat, lon, alt: altRel }, ...route.waypoints.map(([y, x, alt]) => ({ lat: y, lon: x, alt: alt ?? params.alt }))];
		return [{ id: 'preview', key: JSON.stringify(points), droneId, points, frame: 'RELATIVE', numbered: false,
			legs: points.slice(1).map((_, i) => ({ from: i, to: i + 1, kind: 'preview' })) }];
	}

	/** The GOTO targets on the map, sent, waiting for the confirmation or of the replay's moment. */
	function sceneTargets() {
		if (view.replay) {
			return replayRoutes().filter(({ numbered }) => !numbered)
				.map(({ droneId, points }) => ({ key: `replay-${droneId}`, droneId, lat: points[0].lat, lon: points[0].lon }));
		}
		const place = (marker) => ({ lat: marker.getLatLng().lat, lon: marker.getLatLng().lng });
		return [
			...[...gotoTargets].map(([droneId, { marker }]) => ({ key: `goto-${droneId}`, droneId, ...place(marker) })),
			...(pendingCommand?.marker ? [{ key: 'pending', droneId: pendingCommand.droneId, ...place(pendingCommand.marker) }] : []),
		];
	}

	const svgUrl = (svg) => `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;

	view3d = window.OtonomView3d.attach({
		entries: () => [...view.drones.values()].map(sceneEntry),
		routes: () => (view.replay ? replayRoutes()
			: [...missions.assignedRoutes(), ...gotoRoutes(), ...previewRoutes(), missions.draftRoute()].filter(Boolean)),
		trail: () => ({ visible: view.root.hasLayer(view.trailLayer), durationMs: trailDurationMs }),
		conflicts: () => view.conflictsShown.map(({ conflict, severity, nowMs }) => ({
			alarmId: conflict.alarmId, droneId: conflict.droneId, peerDroneId: conflict.peerDroneId, severity,
			stale: conflict.stale, label: Conflict.lineLabel(conflict, nowMs),
			approach: Conflict.showsApproach(conflict)
				? { cpa1: conflict.cpa1, cpa2: conflict.cpa2, label: Conflict.approachLabel(conflict, nowMs) } : null,
		})),
		zones: () => geofences.shown(),
		fences: () => {
			const status = fenceVisible && !view.replay ? fenceStatuses.get(selectedDroneId) : null;
			return status?.polygons?.features?.length
				? { key: `${selectedDroneId}|${JSON.stringify(status.polygons)}`, polygons: status.polygons } : null;
		},
		targets: sceneTargets,
		wantsGround: () => pickingTarget || missions.takesPoint(),
		onGround: ({ lat, lon }) => {
			if (pickingTarget) {
				pickTarget(L.latLng(lat, lon));
			} else {
				missions.addWaypoint(lat, lon);
			}
		},
		droneColor: (droneId) => droneColor(droneId),
		droneLabel: (droneId) => label(droneId),
		markerText: (state) => markerLabel(state),
		ageText: (state) => formatAge(state.ageMs),
		isStale: (state) => isStale(state),
		hasCritical: (droneId) => highestAlarm(view.alarms, droneId) === 'CRITICAL',
		symbol: symbolImage,
		selectedId: () => selectedDroneId,
		select: (droneId) => selectDrone(droneId),
		mapView: () => {
			const { lat, lng } = map.getCenter().wrap();
			return { lat, lon: lng, zoom: map.getZoom() };
		},
		setMapView: ({ lat, lon, zoom }) => map.setView([lat, lon], zoom, { animate: false }),
		block: () => (geofences.isDrawing() ? 'Önce bölge çizimini bitirin veya vazgeçin' : null),
		onChange: () => {
			// A pick that has begun goes on in the other view, unless that has no terrain to pick on.
			if (pickingTarget && groundPickBlock() !== null) {
				cancelPendingCommand();
			}
			renderPickHint();
			updateCommandControls();
			missions.viewChanged();
			geofences.refreshBlock();
		},
		toast: (kind, title, status, detail, ms) => showToast(kind, title, status, detail, ms),
	});

	// Esc ends a map mode first (its own handler does that); only then does it close the drawer.
	Layout.setEscapeGuard(() => pendingCommand !== null || pickingTarget || geofences.isDrawing() || missions.isEditing()
		|| operations.ownsEscape() || view3d.ownsEscape());

	const CONNECTION_STATES = {
		connecting: { text: 'Sunucuya bağlanıyor…', kind: 'pending' },
		connected: { text: 'Sunucuya bağlı', kind: 'ok' },
		disconnected: { text: 'Bağlantı koptu, yeniden deneniyor…', kind: 'crit' },
	};

	function setConnection(state) {
		const { text, kind } = CONNECTION_STATES[state];
		connectionEl.className = `connection ${state}`;
		Ui.setStatusIcon(connectionEl.querySelector('.conn-icon'), kind, text);
		connectionEl.querySelector('.text').textContent = text;
	}

	/** One line: status · name · color · mode · altitude · speed · battery · highest alarm; the age below when stale. */
	function createListItem(source, droneId) {
		const { listEl } = source;
		const item = document.createElement('li');
		item.dataset.droneId = droneId;
		item.tabIndex = 0;
		item.innerHTML = '<span class="link-icon"></span><span class="name"></span>'
			+ '<span class="swatch" title="İHA rengi"></span><span class="mode" title="Uçuş modu"></span>'
			+ '<span class="alt" title="İrtifa (eve göre)"></span><span class="speed" title="Yer hızı"></span>'
			+ '<span class="battery" title="Batarya"></span><span class="alarm-level"></span>'
			+ '<span class="gps-spoof pill" hidden></span>'
			+ '<span class="sim-fault pill warn" hidden></span>'
			+ '<span class="age" hidden></span>';
		item.querySelector('.name').textContent = label(droneId);
		item.querySelector('.swatch').style.background = droneColor(droneId);
		const choose = () => {
			selectDrone(droneId);
			focusDrone(droneId);
		};
		item.addEventListener('click', choose);
		item.addEventListener('keydown', (event) => {
			if (event.key === 'Enter') {
				choose();
			}
		});

		listEl.querySelector('.empty')?.remove();
		// Keep the list ordered by droneId.
		const next = [...listEl.children].find((li) => Number(li.dataset.droneId) > droneId);
		listEl.insertBefore(item, next ?? null);
		return item;
	}

	function setHtml(element, html) {
		if (element.innerHTML !== html) {
			element.innerHTML = html;
		}
	}

	function updateListItem(entry) {
		const { state, listItem } = entry;
		const stale = isStale(state);
		listItem.className = `status-${state.linkStatus.toLowerCase()}`;
		listItem.classList.toggle('no-position', !entry.marker);
		listItem.classList.toggle('selected', state.droneId === selectedDroneId);
		listItem.classList.toggle('is-stale', stale);
		Ui.setStatusIcon(listItem.querySelector('.link-icon'), linkKind(state), linkLabel(state));
		const mode = listItem.querySelector('.mode');
		mode.textContent = state.status?.mode ?? '—';
		mode.title = `Uçuş modu: ${state.status?.mode ?? 'bilinmiyor'}`;
		setHtml(listItem.querySelector('.alt'), Ui.numHtml(state.position?.altRel, 0, 'm'));
		setHtml(listItem.querySelector('.speed'), Ui.numHtml(state.velocity?.groundSpeed, 0, 'm/s'));
		const percent = state.battery?.percent;
		const battery = listItem.querySelector('.battery');
		setHtml(battery, percent == null ? Ui.numHtml(null) : `<span class="num">%${percent}</span>`);
		battery.className = `battery${percent != null && percent <= BATTERY_CRITICAL_PERCENT ? ' crit-text' : ''}`;
		const severity = highestAlarm(entry.source.alarms, state.droneId);
		const alarmEl = listItem.querySelector('.alarm-level');
		if (severity) {
			Ui.setStatusIcon(alarmEl, Ui.SEVERITY_KINDS[severity], `${ALARM_SEVERITY_LABELS[severity]} alarm`);
		} else if (alarmEl.dataset.kind) {
			alarmEl.innerHTML = '';
			delete alarmEl.dataset.kind;
		}
		renderGpsSpoofBadge(listItem.querySelector('.gps-spoof'), state.gpsSpoofing);
		renderSimFaultBadge(listItem.querySelector('.sim-fault'), state.simFaults);
		const age = listItem.querySelector('.age');
		age.hidden = !stale;
		if (stale) {
			age.textContent = staleText(state);
		}
	}

	function focusDrone(droneId) {
		if (view3d.focusDrones([droneId])) {
			return;
		}
		const entry = view.drones.get(droneId);
		if (!entry?.marker) {
			return;
		}
		map.flyTo(entry.marker.getLatLng(), Math.max(map.getZoom(), ZOOM));
	}

	// --- Drones ------------------------------------------------------------------

	function createEntry(source, droneId) {
		const entry = { source, segments: [], marker: null, vector: null, impact: null, symbolKey: null };
		entry.listItem = createListItem(source, droneId);
		source.drones.set(droneId, entry);
		return entry;
	}

	/** A live state of GET /api/drones or /topic/drones; during a replay it only goes into the hidden live layers. */
	function update(state) {
		let entry = drones.get(state.droneId);
		const linkChanged = entry?.state.linkStatus !== state.linkStatus;
		// The mission editor's altitude label follows the drone's terrain data.
		const terrainChanged = entry?.state.terrain?.terrainStatus !== state.terrain?.terrainStatus;
		if (!entry) {
			entry = createEntry(live, state.droneId);
			loadFenceStatus(state.droneId);
		}
		entry.state = state;
		if (linkChanged || terrainChanged) {
			missions.refreshDrones();
			operations.refreshDrones();
		}
		if (linkChanged) {
			restyleTrail(entry);
		}

		const latLng = positionOf(state);
		if (latLng) {
			if (!entry.marker) {
				createMarker(entry, latLng);
			} else {
				entry.marker.setLatLng(latLng);
			}
			if (view === live) {
				view3d.push(state);
			}
			addTrailPoint(entry, latLng);
		}

		if (entry.marker) {
			updateMarker(entry);
		}
		updateVector(entry);
		updateImpact(entry);
		updateListItem(entry);
		if (live.conflictDrawings.size > 0 || conflicts.length > 0) {
			renderConflicts();
		}
		updateFleetSummary();
		missions.updateProgress();
		if (state.droneId === selectedDroneId && view === live) {
			updateCommandControls();
			renderDroneCard();
		}
		if (landingDrones.has(state.droneId) && state.flightPhase === 'GROUND_SAFE') {
			landingDrones.delete(state.droneId);
			showToast('accepted', `${label(state.droneId)} · ${Commands.TYPE_LABELS.LAND}`, 'İndi',
				'Otopilot inişten sonra motorları kapattı', TOAST_ACCEPTED_MS * 2);
		}
		const target = gotoTargets.get(state.droneId);
		if (target && latLng && map.distance(latLng, target.marker.getLatLng()) < ARRIVAL_RADIUS_M) {
			removeGotoTarget(state.droneId);
		}
	}

	function createMarker(entry, latLng) {
		const droneId = entry.state.droneId;
		// The icon has no size: its parts are placed around the position (map.css .drone-mark).
		const icon = L.divIcon({
			className: 'drone-marker',
			iconSize: [0, 0],
			iconAnchor: [0, 0],
			html: `<div class="drone-mark" style="--drone-color: ${droneColor(droneId)}">
					<div class="drone-leader" hidden></div>
					<div class="drone-symbol"></div>
					<svg class="drone-plane" viewBox="0 0 24 24"><path d="${PLANE_PATH}"/></svg>
					<span class="drone-label"></span>
					<span class="drone-age"></span>
				</div>`,
		});
		// The marker's DOM is updated in place (see updateMarker) instead of calling
		// setIcon, which would rebuild it several times a second and swallow clicks.
		entry.marker = L.marker(latLng, { icon, title: label(droneId) }).addTo(entry.source.markerLayer);
		// Its values are on the card of the selected drone.
		entry.marker.on('click', () => selectDrone(droneId));
	}

	/** symbolKey -> { svg, anchor, width } of a milsymbol symbol, so it is drawn once per look, not per update. */
	const symbolCache = new Map();

	/** milsymbol takes frameColor only as a color mode (one color per standard identity); a string is ignored. */
	function colorMode(color) {
		return { Civilian: color, Friend: color, Hostile: color, Neutral: color, Unknown: color, Suspect: color };
	}

	/**
	 * The APP-6 symbol: friendly UAV frame filled with the drone's color (gray while its data is stale),
	 * with the fixed-wing airplane (PLANE_PATH, nose up) drawn inside in --uav-ink instead of milsymbol's
	 * icon. milsymbol draws in its own units (the octagon is 50..150, its center 100,100), which the
	 * SVG's viewBox maps to SYMBOL_SIZE px; the airplane is added in those units.
	 */
	function militarySymbol(color, stale) {
		const key = `${color}|${stale}`;
		let symbol = symbolCache.get(key);
		if (!symbol) {
			const ink = Ui.color('--uav-ink');
			const ms = new window.ms.Symbol(UAV_SIDC, {
				size: SYMBOL_SIZE,
				icon: false,
				frameColor: colorMode(ink),
				fillColor: stale ? Ui.color('--text-3') : color,
				fillOpacity: 1,
				outlineColor: Ui.color('--bg-0'),
				outlineWidth: 2,
			});
			const plane = `<path d="${PLANE_PATH}" fill="${ink}" transform="translate(100 99) scale(${SYMBOL_ICON_SCALE}) `
				+ 'translate(-12 -12)"/>';
			const svg = ms.asSVG().replace(/<\/svg>\s*$/, `${plane}</svg>`);
			symbol = { svg, anchor: ms.getAnchor(), width: ms.getSize().width, key };
			symbolCache.set(key, symbol);
		}
		return symbol;
	}

	function updateMarker(entry) {
		const { state, marker } = entry;
		const element = marker.getElement();
		if (!element) {
			return;
		}
		const mark = element.querySelector('.drone-mark');
		const status = state.linkStatus.toLowerCase();
		const ring = highestAlarm(entry.source.alarms, state.droneId) === 'CRITICAL' ? ' has-critical' : '';
		const selected = state.droneId === selectedDroneId ? ' selected' : '';
		mark.className = `drone-mark status-${status}${ring}${selected}`;

		const symbolEl = mark.querySelector('.drone-symbol');
		const plane = mark.querySelector('.drone-plane');
		const labelEl = mark.querySelector('.drone-label');
		const ageEl = mark.querySelector('.drone-age');
		let labelLeft = 18;
		if (symbology === 'military' && window.ms) {
			const symbol = militarySymbol(droneColor(state.droneId), isStale(state));
			if (entry.symbolKey !== symbol.key) {
				symbolEl.innerHTML = symbol.svg;
				symbolEl.style.left = `${-symbol.anchor.x}px`;
				symbolEl.style.top = `${-symbol.anchor.y}px`;
				entry.symbolKey = symbol.key;
			}
			symbolEl.hidden = false;
			plane.style.display = 'none';
			labelLeft = Math.round(symbol.width - symbol.anchor.x) + 4;
		} else {
			symbolEl.hidden = true;
			entry.symbolKey = null;
			plane.style.display = '';
			const heading = state.position?.heading;
			plane.style.transform = heading == null ? '' : `rotate(${heading}deg)`;
		}
		entry.labelLeft = labelLeft;
		labelEl.textContent = markerLabel(state);
		ageEl.textContent = !isStale(state) ? ''
			: `${state.replay && state.linkStatus === 'LOST' ? 'veri yok: ' : ''}${formatAge(state.ageMs)}`;
		placeLabel(entry);
		scheduleLabelLayout();
	}

	// --- Labels of overlapping drones ------------------------------------------------

	/** droneId -> { dx, dy, leader } of MissionLogic.labelOffsets, from the last layout. */
	let labelOffsets = {};
	let labelLayoutPending = false;

	/** Lays the labels out again at the next frame; many updates in one frame cost one layout. */
	function scheduleLabelLayout() {
		if (labelLayoutPending) {
			return;
		}
		labelLayoutPending = true;
		requestAnimationFrame(() => {
			labelLayoutPending = false;
			layoutLabels();
		});
	}

	/**
	 * Stacks the labels of drones whose symbols are closer than 40 px on the screen, each tied to its
	 * symbol by a thin leader line (MissionLogic.labelOffsets); the others keep their normal place.
	 */
	function layoutLabels() {
		const markers = [];
		view.drones.forEach((entry) => {
			if (entry.marker && entry.marker.getElement() && map.hasLayer(entry.marker)) {
				const point = map.latLngToLayerPoint(entry.marker.getLatLng());
				markers.push({ id: entry.state.droneId, x: point.x, y: point.y, labelLeft: entry.labelLeft ?? 18,
					stale: isStale(entry.state) });
			}
		});
		labelOffsets = MissionLogic.labelOffsets(markers);
		view.drones.forEach((entry) => placeLabel(entry));
	}

	/** Puts the drone's label (and age) where the last layout said, with its leader line when moved. */
	function placeLabel(entry) {
		const element = entry.marker?.getElement();
		if (!element) {
			return;
		}
		const offset = labelOffsets[entry.state.droneId]
			?? { dx: entry.labelLeft ?? 18, dy: MissionLogic.LABEL_TOP_PX, leader: false };
		const labelEl = element.querySelector('.drone-label');
		const ageEl = element.querySelector('.drone-age');
		const leaderEl = element.querySelector('.drone-leader');
		labelEl.style.left = `${Math.round(offset.dx)}px`;
		labelEl.style.top = `${Math.round(offset.dy)}px`;
		ageEl.style.left = `${Math.round(offset.dx)}px`;
		ageEl.style.top = `${Math.round(offset.dy + MissionLogic.LABEL_AGE_TOP_PX)}px`;
		leaderEl.hidden = !offset.leader;
		if (offset.leader) {
			// From the symbol's center to the middle of the label's left edge; the symbol covers its start.
			const x = offset.dx;
			const y = offset.dy + MissionLogic.LABEL_MID_PX;
			leaderEl.style.width = `${Math.hypot(x, y)}px`;
			leaderEl.style.transform = `rotate(${Math.atan2(y, x)}rad)`;
		}
	}

	// Zooming changes the symbols' distances on the screen: zoomed in far enough, the labels go back.
	map.on('zoomend viewreset', scheduleLabelLayout);

	/** "IHA-2 / 098m / 22": name, altitude above home (m, 3 digits), ground speed (m/s). */
	function markerLabel(state) {
		const alt = state.position?.altRel;
		const speed = state.velocity?.groundSpeed;
		const altText = alt == null ? '---' : (alt < 0 ? String(Math.round(alt)) : String(Math.round(alt)).padStart(3, '0'));
		const speedText = speed == null ? '--' : String(Math.round(speed));
		return `${label(state.droneId)} / ${altText}m / ${speedText}`;
	}

	/**
	 * The speed vector: from the drone along its heading, as long as the way flown in VECTOR_SECONDS.
	 * Not drawn for a LOST drone, without a heading or speed, or below VECTOR_MIN_SPEED_MS.
	 */
	function updateVector(entry) {
		const { state } = entry;
		const start = positionOf(state);
		const heading = state.position?.heading;
		const speed = state.velocity?.groundSpeed;
		if (!start || state.linkStatus === 'LOST' || heading == null || speed == null || speed < VECTOR_MIN_SPEED_MS) {
			if (entry.vector) {
				entry.source.vectorLayer.removeLayer(entry.vector);
			}
			entry.vector = null;
			return;
		}
		const distance = speed * VECTOR_SECONDS;
		const bearing = heading * Math.PI / 180;
		const end = L.latLng(
			start.lat + distance * Math.cos(bearing) / M_PER_DEG_LAT,
			start.lng + distance * Math.sin(bearing) / (M_PER_DEG_LAT * Math.cos(start.lat * Math.PI / 180)));
		const style = {
			color: droneColor(state.droneId),
			weight: 2,
			opacity: isStale(state) ? 0.9 * STALE_OPACITY : 0.9,
			interactive: false,
			pane: 'vectors',
		};
		if (!entry.vector) {
			entry.vector = L.polyline([start, end], style).addTo(entry.source.vectorLayer);
		} else {
			entry.vector.setLatLngs([start, end]);
			entry.vector.setStyle(style);
		}
	}

	/**
	 * The estimated impact point of a drone that cannot make it home (Impact.impactOf): a --crit dashed line from
	 * the drone, a dashed uncertainty circle, an X and the mono label "Tahmini düşme ±300 m"; for the selected drone
	 * the label also gives the distance, the time and the no-fly zone it lies in. Removed as soon as the core sends
	 * none (the drone can make it home again, landed, or its position is unknown). Faded with stale data.
	 */
	function updateImpact(entry) {
		const { state } = entry;
		const point = Impact.impactOf(state);
		const start = positionOf(state);
		if (!point || !start) {
			if (entry.impact) {
				impactLayer.removeLayer(entry.impact.line);
				impactLayer.removeLayer(entry.impact.circle);
				impactLayer.removeLayer(entry.impact.mark);
				entry.impact = null;
			}
			return;
		}
		const end = L.latLng(point.lat, point.lon);
		const crit = Ui.color('--crit');
		const fade = isStale(state) ? STALE_OPACITY : 1;
		const lineStyle = { color: crit, weight: 2, opacity: 0.9 * fade, dashArray: '6 6' };
		const circleStyle = { color: crit, weight: 1.5, opacity: 0.8 * fade, dashArray: '4 4', fillColor: crit,
			fillOpacity: 0.08 * fade };
		if (!entry.impact) {
			const common = { interactive: false, pane: 'vectors' };
			entry.impact = {
				line: L.polyline([start, end], { ...lineStyle, ...common }).addTo(impactLayer),
				circle: L.circle(end, { radius: point.radiusM, ...circleStyle, ...common }).addTo(impactLayer),
				mark: L.marker(end, { icon: IMPACT_ICON, interactive: false, keyboard: false }).addTo(impactLayer),
			};
			entry.impact.mark.bindTooltip('', { permanent: true, direction: 'right', offset: [10, 0],
				className: 'impact-label' });
		} else {
			entry.impact.line.setLatLngs([start, end]).setStyle(lineStyle);
			entry.impact.circle.setLatLng(end).setRadius(point.radiusM).setStyle(circleStyle);
			entry.impact.mark.setLatLng(end);
		}
		entry.impact.mark.setOpacity(fade);
		const lines = state.droneId === selectedDroneId ? Impact.detailLines(point) : [Impact.label(point)];
		const html = lines.map((line) => Ui.escapeHtml(line)).join('<br>');
		const tooltip = entry.impact.mark.getTooltip();
		if (tooltip.getContent() !== html) {
			tooltip.setContent(html);
		}
		placeImpactLabel(entry);
	}

	/**
	 * The impact label on the side of its X where it does not run under the selected drone's card (Impact.labelPlacement);
	 * to the right when no card is open. Placed again whenever the map moves.
	 */
	function placeImpactLabel(entry) {
		const tooltip = entry.impact?.mark.getTooltip();
		const element = tooltip?.getElement();
		if (!element) {
			return;
		}
		let place = { side: 'right', offset: Impact.labelOffset('right') };
		if (!cardEl.hidden) {
			const origin = map.getContainer().getBoundingClientRect();
			const box = cardEl.getBoundingClientRect();
			const card = { left: box.left - origin.left, top: box.top - origin.top, right: box.right - origin.left,
				bottom: box.bottom - origin.top };
			const at = map.latLngToContainerPoint(entry.impact.mark.getLatLng());
			place = Impact.labelPlacement(at.x, at.y, { width: element.offsetWidth, height: element.offsetHeight }, [card]);
		}
		const offset = tooltip.options.offset;
		if (tooltip.options.direction !== place.side || offset?.[0] !== place.offset[0] || offset?.[1] !== place.offset[1]) {
			tooltip.options.direction = place.side;
			tooltip.options.offset = place.offset;
			tooltip.update();
		}
	}

	// --- Onboard fences -------------------------------------------------------------

	function fenceText(fence) {
		switch (fence?.status) {
			case 'SYNCED':
				// An empty list was uploaded: the autopilot's fence is off.
				return fence.zoneCount === 0
					? 'Yakında bölge yok'
					: `Güncel (${fence.zoneCount} bölge, ${fence.vertexCount} köşe)`;
			case 'PENDING':
				return 'Yükleniyor';
			case 'FAILED':
				return `Hata: ${fence.lastError ?? 'bilinmiyor'}`;
			case 'DISABLED':
				return 'Kapalı';
			default:
				return null;
		}
	}

	function loadFenceStatus(droneId) {
		Auth.fetch(`/api/drones/${droneId}/fence`)
			.then((response) => (response.ok ? response.json() : null))
			.then((fence) => {
				if (fence) {
					handleFenceStatus(fence);
				}
			})
			.catch((error) => console.error(`${label(droneId)} otopilot bölgeleri alınamadı:`, error));
	}

	function handleFenceStatus(fence) {
		fenceStatuses.set(fence.droneId, fence);
		if (fence.droneId === selectedDroneId) {
			renderDroneCard();
			renderFenceLayer();
		}
	}

	/** Draws the selected drone's onboard polygons while the switch is on. */
	function renderFenceLayer() {
		fenceLayer.clearLayers();
		const polygons = fenceStatuses.get(selectedDroneId)?.polygons;
		if (!fenceVisible || view.replay || !polygons?.features?.length) {
			map.removeLayer(fenceLayer);
			return;
		}
		// Not interactive: a click goes through to the map (GOTO target) or the zone below.
		L.geoJSON(polygons, { style: fenceStyle(), interactive: false }).addTo(fenceLayer);
		fenceLayer.addTo(map);
	}

	// --- Commands ------------------------------------------------------------------

	function setupCommandControls(container) {
		commandTargetEl = container.querySelector('.command-target');
		commandButtons = [...container.querySelectorAll('button[data-command]')];
		commandHintEl = container.querySelector('.command-hint');
		takeoffAltEl = container.querySelector('.takeoff-alt input');
		takeoffButtonEl = container.querySelector('.takeoff-button');
		takeoffAltEl.addEventListener('input', updateTakeoffButtonLabel);
		takeoffAltEl.addEventListener('keydown', (event) => {
			if (event.key === 'Enter') {
				onCommandButton('TAKEOFF');
			}
		});
		confirmEl = container.querySelector('.command-confirm');
		confirmTextEl = confirmEl.querySelector('.text');
		confirmYesEl = confirmEl.querySelector('.confirm-yes');
		confirmWarningsEl = confirmEl.querySelector('.conflict-warnings');
		confirmRaiseEl = confirmEl.querySelector('.confirm-raise');
		confirmRaiseEl.addEventListener('click', () => confirmPendingCommand(true));
		commandButtons.forEach((button) => {
			button.addEventListener('click', () => onCommandButton(button.dataset.command));
		});
		// Not the function itself: the click event would count as raised.
		confirmYesEl.addEventListener('click', () => confirmPendingCommand());
		confirmEl.querySelector('.confirm-no').addEventListener('click', cancelPendingCommand);
		updateCommandControls();
	}

	function selectDrone(droneId) {
		if (selectedDroneId === droneId) {
			return;
		}
		cancelPendingCommand();
		const previous = view.drones.get(selectedDroneId);
		selectedDroneId = droneId;
		// "Seçili İHA'nın yanına taşı" of the mission editor depends on the selection.
		missions.refreshDrones();
		[previous, view.drones.get(droneId)].forEach((entry) => {
			if (entry) {
				updateListItem(entry);
				if (entry.marker) {
					updateMarker(entry);
				}
				updateImpact(entry);    // the selected drone's label also gives the distance and the time
			}
		});
		updateCommandControls();
		renderDroneCard();
		renderFenceLayer();
		// Space acknowledges the selected drone's critical alarm first.
		if (alarms.size > 0) {
			renderAlarms();
		}
	}

	function isOnline(droneId) {
		return drones.get(droneId)?.state.linkStatus === 'ONLINE';
	}

	/** Buttons work only for a selected, ONLINE drone and while no confirm box or point pick is open. */
	function updateCommandControls() {
		const entry = view.drones.get(selectedDroneId);
		const replayBlock = replay?.commandBlock() ?? null;
		const roleBlock = Auth.need('OPERATOR');
		// Why the card's buttons are off as a whole, next to the drone's name; empty when they work.
		let offlineReason = null;
		let targetText = '';
		if (!entry) {
			offlineReason = 'İHA seçilmedi';
		} else if (replayBlock !== null) {
			offlineReason = replayBlock;
			targetText = replayBlock;
		} else if (roleBlock !== null) {
			offlineReason = roleBlock;
			targetText = entry.state.statusText ?? '';
		} else if (entry.state.linkStatus !== 'ONLINE') {
			const link = LINK_LABELS[entry.state.linkStatus] ?? entry.state.linkStatus;
			offlineReason = `${link}, komut gönderilemez`;
			// The link state is already next to the name.
			targetText = 'Komut gönderilemez';
		} else {
			// The core's status line, e.g. "Görevde · Şafak Operasyonu" or "Yerde, motorlar kapalı".
			targetText = entry.state.statusText ?? '';
			if (entry.state.missionOutdated) {
				targetText += ' · eski sürüm';
			}
		}
		commandTargetEl.textContent = targetText;
		commandTargetEl.hidden = targetText === '';
		commandTargetEl.title = targetText;
		const online = replayBlock === null && roleBlock === null && isOnline(selectedDroneId);
		commandButtons.forEach((button) => {
			const reason = online ? blockReason(selectedDroneId, button.dataset.command)
				?? (button.dataset.command === 'GOTO' ? groundPickBlock() : null) : null;
			button.disabled = !online || pendingCommand !== null || reason !== null;
			// A disabled button says why on hover; an enabled one gives its full name.
			const pendingReason = pendingCommand !== null ? 'Önce bekleyen komutu gönderin veya vazgeçin' : null;
			button.title = reason ?? offlineReason ?? pendingReason ?? button.dataset.title ?? '';
			button.classList.toggle('grounded', reason !== null);
			// The primary action (DESIGN.md 5) is the core's primaryCommand: Havalan on the ground, Bekle on a
			// mission in the air, Göreve devam off it; the rest are ghosts.
			const primary = entry != null && button.dataset.command === entry.state.primaryCommand;
			button.classList.toggle('primary', primary);
			button.classList.toggle('ghost', !primary);
			if (button.dataset.command === 'TAKEOFF') {
				takeoffAltEl.disabled = button.disabled;
			}
		});
		const pendingBlocked = pendingCommand !== null
			&& blockReason(pendingCommand.droneId, pendingCommand.type) !== null;
		// A GOTO waits for its route preview and cannot go when the preview found no route.
		const routeNotReady = pendingCommand?.type === 'GOTO' && !pendingCommand.route;
		confirmYesEl.disabled = !(pendingCommand && isOnline(pendingCommand.droneId)) || pendingBlocked || routeNotReady;
		confirmYesEl.title = confirmYesEl.disabled
			? (routeNotReady ? 'Rota hazır değil' : 'Komut şu an gönderilemez') : '';
		confirmRaiseEl.disabled = confirmYesEl.disabled;
		confirmRaiseEl.title = confirmYesEl.disabled ? confirmYesEl.title
			: 'Hedef irtifası bu kadar yükseltilerek gönderilir';
		// A drone that drops offline, or whose state no longer allows the command (it
		// landed during a GOTO, took off during a TAKEOFF), cannot take it.
		if ((pickingTarget && !online) || pendingBlocked) {
			cancelPendingCommand();
		}
	}

	/**
	 * Why the drone cannot take the command now, or null: the core's reason from its live state
	 * (availableCommands, the same table as its 409 checks). A state without the field (an older
	 * core) blocks nothing; the core still refuses what it must.
	 */
	function blockReason(droneId, type) {
		const availability = drones.get(droneId)?.state?.availableCommands?.[type];
		return availability && !availability.enabled ? (availability.reason ?? 'Şu an verilemez') : null;
	}

	/** The altitude in the takeoff box, or null when it is not a number within the limits. */
	function takeoffAltitude() {
		const alt = Number(takeoffAltEl.value);
		if (takeoffAltEl.value.trim() === '' || !Number.isFinite(alt)
			|| alt < TAKEOFF_MIN_ALT_M || alt > TAKEOFF_MAX_ALT_M) {
			return null;
		}
		return Math.round(alt);
	}

	/** Keeps the altitude in the takeoff button's tooltip in step with the box next to it. */
	function updateTakeoffButtonLabel() {
		const alt = takeoffAltitude();
		takeoffButtonEl.dataset.title = alt === null
			? `Havalan (irtifa ${TAKEOFF_MIN_ALT_M}-${TAKEOFF_MAX_ALT_M} m olmalı)`
			: `Havalan (${alt} m)`;
		if (!takeoffButtonEl.disabled) {
			takeoffButtonEl.title = takeoffButtonEl.dataset.title;
		}
	}

	function onCommandButton(type) {
		const droneId = selectedDroneId;
		if (Auth.need('OPERATOR') !== null || replay.isOpen() || !isOnline(droneId) || pendingCommand || blockReason(droneId, type) !== null) {
			return;
		}
		if (type === 'GOTO') {
			if (groundPickBlock() !== null) {
				return;
			}
			startPickingTarget(droneId);
		} else if (type === 'TAKEOFF') {
			const alt = takeoffAltitude();
			if (alt === null) {
				showToast('failed', `${label(droneId)} · ${Commands.TYPE_LABELS.TAKEOFF}`, 'Gönderilemedi',
					`İrtifa ${TAKEOFF_MIN_ALT_M}-${TAKEOFF_MAX_ALT_M} m arasında olmalı`, TOAST_FAILED_MS);
				takeoffAltEl.focus();
				return;
			}
			takeoffAltEl.value = String(alt);
			updateTakeoffButtonLabel();
			askConfirm({ type, droneId, params: { alt } },
				`${label(droneId)} ${alt} m'ye havalanacak. Onaylıyor musun?`, 'Havalan');
		} else if (type === 'RTL') {
			askConfirm({ type, droneId, params: {} }, `${label(droneId)} eve dönecek (RTL). Onaylıyor musun?`, 'Eve dön');
		} else if (type === 'RESUME_MISSION') {
			askConfirm({ type, droneId, params: {} },
				`${label(droneId)} AUTO moda geçip atanmış görevine devam edecek. Onaylıyor musun?`, 'Göreve devam');
		} else if (type === 'DISARM') {
			askConfirm({ type, droneId, params: {} },
				`${label(droneId)} motorları kapatılacak (disarm). Onaylıyor musun?`, 'Motoru kapat');
		} else if (type === 'LAND') {
			// The core plans the approach and checks it against the zones; a blocked one comes back as 409.
			askConfirm({ type, droneId, params: {} }, `${label(droneId)} home noktasına iniş yapsın mı? Önce `
				+ "iniş yönünün tersinden 1,2 km geride 60 m'deki yaklaşma noktasına gider, sonra iner.", 'İniş yap');
		} else {
			sendCommand(droneId, type, {});
		}
	}

	function renderPickHint() {
		commandHintEl.textContent = `Hedef için ${view3d.isOpen() ? 'araziye' : 'haritaya'} tıklayın · Esc: iptal`;
	}

	function startPickingTarget(droneId) {
		geofences.cancelDrawing();
		pendingCommand = { type: 'GOTO', droneId };
		pickingTarget = true;
		renderPickHint();
		commandHintEl.hidden = false;
		map.getContainer().classList.add('picking-target');
		updateCommandControls();
	}

	map.on('click', (event) => {
		if (pickingTarget) {
			pickTarget(event.latlng.wrap());
		}
	});

	/** The GOTO target clicked on the 2D map or on the 3D view's terrain: its route is asked for, then the confirmation. */
	function pickTarget(latLng) {
		pickingTarget = false;
		commandHintEl.hidden = true;
		map.getContainer().classList.remove('picking-target');

		const { droneId } = pendingCommand;
		pendingCommand.params = { lat: round7(latLng.lat), lon: round7(latLng.lng), alt: GOTO_DEFAULT_ALT_M };
		pendingCommand.marker = createTargetMarker(droneId, latLng);
		askConfirm(pendingCommand, 'Rota hesaplanıyor…', 'Git');
		previewRoute(pendingCommand);
	}

	/** Asks for the route of a GOTO waiting in the confirm box, then shows it there and on the map. */
	async function previewRoute(command) {
		const { droneId, params } = command;
		let route;
		try {
			route = await Commands.previewRoute(droneId, params);
		} catch (error) {
			if (pendingCommand === command) {
				confirmTextEl.textContent = `${label(droneId)}: ${error.message}`;
			}
			return;
		}
		if (pendingCommand !== command) {
			return; // cancelled meanwhile
		}
		command.route = route;
		command.previewLayer = drawRoute(droneId, route.waypoints, true);
		confirmTextEl.textContent = routeSummary(route);
		command.conflicts = route.conflicts ?? [];
		showConflicts(command.conflicts);
		updateCommandControls();
		confirmYesEl.focus();
	}

	/** "Doğrudan rota, 1,8 km" or "Rota 2 bölgeyi dolaşıyor (X, Y), 3,2 km, ~2 dk 20 sn". */
	function routeSummary(route) {
		const distance = formatDistance(route.distanceM);
		if (route.direct) {
			return `Doğrudan rota, ${distance}`;
		}
		const zones = route.avoidedZones;
		return `Rota ${zones.length} bölgeyi dolaşıyor (${zones.join(', ')}), ${distance}, ${formatEta(route.etaS)}`;
	}

	/**
	 * The route from the drone's current position through waypoints ([lat, lon, ...]): dashed with
	 * its turning points while previewed, thin and solid once flown. Not interactive, so a click
	 * still reaches the map.
	 */
	function drawRoute(droneId, waypoints, preview) {
		const start = positionOf(drones.get(droneId)?.state);
		const points = waypoints.map((point) => L.latLng(point[0], point[1]));
		const color = droneColor(droneId);
		const layer = L.layerGroup();
		L.polyline(start ? [start, ...points] : points, preview
			? { color, weight: 3, opacity: 0.9, dashArray: '6 6', interactive: false }
			: { color, weight: 1.5, opacity: 0.7, interactive: false }).addTo(layer);
		if (preview) {
			points.slice(0, -1).forEach((point) => L.circleMarker(point, {
				radius: 4, color, weight: 2, fillColor: Ui.color('--bg-1'), fillOpacity: 1, interactive: false,
			}).addTo(layer));
		}
		return layer.addTo(targetLayer);
	}

	document.addEventListener('keydown', (event) => {
		if (event.key === 'Escape' && pendingCommand) {
			cancelPendingCommand();
		}
	});

	/**
	 * The warnings of the check before a command under the confirm text, and the raise button beside the action's;
	 * nothing without conflicts. They never block: the action's button stays as it is.
	 */
	function showConflicts(conflicts) {
		const Conflict = window.OtonomConflict;
		const lines = Conflict.commandWarnings(conflicts);
		const note = Conflict.raiseNote(conflicts, label);
		confirmWarningsEl.replaceChildren(...[...lines, ...(note ? [note] : [])].map((line) => {
			const div = document.createElement('div');
			div.textContent = line;
			return div;
		}));
		confirmWarningsEl.hidden = lines.length === 0;
		const raise = Conflict.raiseLabel(conflicts);
		confirmRaiseEl.hidden = raise === null;
		confirmRaiseEl.textContent = raise === null ? '' : Ui.upper(raise);
	}

	function askConfirm(command, text, yesLabel = 'Gönder') {
		pendingCommand = command;
		showConflicts([]);
		confirmTextEl.textContent = text;
		confirmYesEl.textContent = Ui.upper(yesLabel);
		confirmEl.hidden = false;
		updateCommandControls();
		confirmYesEl.focus();
	}

	/** @param raised true: the "+30 m irtifayla gönder" of the check before a command (a GOTO only) */
	function confirmPendingCommand(raised = false) {
		const command = pendingCommand;
		if (!command || replay.isOpen() || !isOnline(command.droneId) || blockReason(command.droneId, command.type) !== null) {
			return;
		}
		pendingCommand = null;
		confirmEl.hidden = true;
		dropTarget(command.previewLayer);
		updateCommandControls();
		const params = raised && command.conflicts?.length
			? window.OtonomConflict.raisedGoto(command.params, command.conflicts, GOTO_MAX_ALT_M) : command.params;
		sendCommand(command.droneId, command.type, params, command.marker);
	}

	function cancelPendingCommand() {
		if (!pendingCommand && !pickingTarget) {
			return;
		}
		dropTarget(pendingCommand?.marker);
		dropTarget(pendingCommand?.previewLayer);
		pendingCommand = null;
		pickingTarget = false;
		commandHintEl.hidden = true;
		confirmEl.hidden = true;
		map.getContainer().classList.remove('picking-target');
		updateCommandControls();
	}

	async function sendCommand(droneId, type, params, targetMarker) {
		try {
			const command = await Commands.send(droneId, type, params);
			if (targetMarker) {
				// The core planned the route again; a ROUTE answer carries the waypoints it sends.
				const waypoints = command.type === 'ROUTE' ? command.params.waypoints : [[params.lat, params.lon]];
				const { lat, lon, altRel } = drones.get(droneId)?.state.position ?? {};
				const path = [...(lat == null || altRel == null ? [] : [{ lat, lon, alt: altRel }]),
					...waypoints.map(([y, x, alt]) => ({ lat: y, lon: x, alt: alt ?? command.params.alt ?? params.alt }))];
				setGotoTarget(droneId, targetMarker, drawRoute(droneId, waypoints, false), command.id, path);
			}
			handleCommandEvent(command);
		} catch (error) {
			dropTarget(targetMarker);
			showToast('failed', `${label(droneId)} · ${Commands.TYPE_LABELS[type] ?? type}`,
				'Gönderilemedi', error.message, TOAST_FAILED_MS);
		}
	}

	// --- GOTO target markers -----------------------------------------------------------

	function createTargetMarker(droneId, latLng, layer = targetLayer) {
		const icon = L.divIcon({
			className: 'goto-target',
			iconSize: [18, 18],
			iconAnchor: [9, 9],
			html: `<span style="--drone-color: ${droneColor(droneId)}"></span>`,
		});
		return L.marker(latLng, { icon, interactive: false, keyboard: false }).addTo(layer);
	}

	/** Takes a target, route or preview off the map for good (nothing when there is none). */
	function dropTarget(layer) {
		if (layer) {
			targetLayer.removeLayer(layer);
		}
	}

	/** One target per drone: a new GOTO replaces the previous one. */
	function setGotoTarget(droneId, marker, line, commandId, path) {
		removeGotoTarget(droneId);
		gotoTargets.set(droneId, { marker, line, commandId, path });
		// The result may already have arrived over STOMP before the POST answered.
		const status = commandStatuses.get(commandId);
		if (status) {
			removeFailedGotoTarget(commandId, status);
		}
	}

	/** The routes to the GOTO targets for the 3D view; their altitudes are above the home (command-v1.md). */
	function gotoRoutes() {
		return [...gotoTargets].map(([droneId, { commandId, path }]) => ({
			id: `goto-${droneId}`, key: commandId, droneId, points: path, frame: 'RELATIVE', numbered: false,
			legs: path.slice(1).map((_, i) => ({ from: i, to: i + 1, kind: 'goto' })),
		}));
	}

	/** The target of a GOTO that did not succeed is taken off the map. */
	function removeFailedGotoTarget(commandId, status) {
		if (!Commands.isFinal(status) || status === 'ACCEPTED') {
			return;
		}
		for (const [droneId, target] of gotoTargets) {
			if (target.commandId === commandId) {
				removeGotoTarget(droneId);
			}
		}
	}

	function removeGotoTarget(droneId) {
		const target = gotoTargets.get(droneId);
		if (target) {
			dropTarget(target.marker);
			dropTarget(target.line);
			gotoTargets.delete(droneId);
		}
	}

	// --- Command results (toasts) --------------------------------------------------------

	const toastContainer = document.createElement('div');
	toastContainer.className = 'toasts';
	toastContainer.setAttribute('role', 'status');
	toastContainer.setAttribute('aria-live', 'polite');
	document.body.append(toastContainer);

	/** commandId -> { element, status, timer } */
	const commandToasts = new Map();
	/** commandId -> last known status; bounded, oldest entries are forgotten. */
	const commandStatuses = new Map();

	/** A CommandDto from /topic/commands or from a POST answer. */
	function handleCommandEvent(command) {
		const known = commandStatuses.get(command.id);
		// A late PENDING must not overwrite a final status.
		if (known && Commands.isFinal(known) && !Commands.isFinal(command.status)) {
			return;
		}
		commandStatuses.delete(command.id);
		commandStatuses.set(command.id, command.status);
		if (commandStatuses.size > COMMAND_STATUS_MEMORY) {
			commandStatuses.delete(commandStatuses.keys().next().value);
		}
		trackLanding(command);
		// The core sends FENCE_UPLOAD by itself, often; its state is in the drone's popup instead.
		if (command.type !== 'FENCE_UPLOAD') {
			showCommandToast(command);
			// Another command for the drone ends the route it was flying.
			if (gotoTargets.has(command.droneId) && gotoTargets.get(command.droneId).commandId !== command.id) {
				removeGotoTarget(command.droneId);
			}
		}
		removeFailedGotoTarget(command.id, command.status);
	}

	function showCommandToast(command) {
		let toast = commandToasts.get(command.id);
		if (!toast) {
			toast = { element: null, status: null, timer: null };
			commandToasts.set(command.id, toast);
		}
		toast.status = command.status;
		const cls = Commands.statusClass(command.status);
		// The adapter separates the parts of a detail with "; " (e.g. one per PreArm reason).
		// The core's note (e.g. the terrain fallback) is shown in every state.
		// The core's Turkish text (detailText) keeps the "; " between the parts.
		const parts = [cls === 'failed' ? Commands.detailText(command)?.split('; ').join('\n') : null, command.note]
			.filter(Boolean);
		const detail = parts.length > 0 ? parts.join('\n') : null;
		let duration = cls === 'pending' ? TOAST_PENDING_MS : (cls === 'accepted' ? TOAST_ACCEPTED_MS : TOAST_FAILED_MS);
		if (command.status === 'REJECTED') {
			duration = TOAST_REJECTED_MS;
		}
		toast.element = renderToast(toast.element, cls, `${label(command.droneId)} · ${Commands.typeLabel(command)}`,
			Commands.statusLabel(command.status), detail);
		clearTimeout(toast.timer);
		toast.timer = setTimeout(() => {
			toast.element.remove();
			commandToasts.delete(command.id);
		}, duration);
	}

	/** droneId -> { element, timer } of the drone's mission launch toast; each step updates it. */
	const launchToasts = new Map();
	const TOAST_LAUNCH_ACTIVE_MS = 130000;

	/** A MissionLaunchDto from /topic/missions: one toast per drone, updated at every step. */
	function showLaunchToast(launch) {
		let toast = launchToasts.get(launch.droneId);
		if (!toast) {
			toast = { element: null, timer: null };
			launchToasts.set(launch.droneId, toast);
		}
		let cls = 'pending';
		let duration = TOAST_LAUNCH_ACTIVE_MS;
		if (launch.status === 'RUNNING') {
			cls = 'accepted';
			duration = TOAST_ACCEPTED_MS;
		} else if (launch.status === 'FAILED') {
			cls = 'failed';
			duration = TOAST_REJECTED_MS;
		}
		toast.element = renderToast(toast.element, cls, `${label(launch.droneId)} · Görev: ${launch.missionName}`,
			missions.launchLabel(launch.status), launch.reason);
		clearTimeout(toast.timer);
		const element = toast.element;
		toast.timer = setTimeout(() => {
			element.remove();
			if (launchToasts.get(launch.droneId)?.element === element) {
				launchToasts.delete(launch.droneId);
			}
		}, duration);
		// A toast closed by a click starts again with the next step.
		element.addEventListener('click', () => launchToasts.delete(launch.droneId), { once: true });
	}

	/** Drones whose LAND was sent and not refused; the next disarm of one of them is its touchdown. */
	const landingDrones = new Set();

	function trackLanding(command) {
		if (command.type === 'LAND') {
			if (Commands.isFinal(command.status) && command.status !== 'ACCEPTED') {
				landingDrones.delete(command.droneId);
			} else {
				landingDrones.add(command.droneId);
			}
		} else if (command.type !== 'FENCE_UPLOAD' && !command.type.startsWith('FAULT_')) {
			// Another flight command ends the landing.
			landingDrones.delete(command.droneId);
		}
	}

	/** A toast that belongs to no command, e.g. a refused POST. */
	function showToast(cls, title, statusText, detail, duration) {
		const element = renderToast(null, cls, title, statusText, detail);
		setTimeout(() => element.remove(), duration);
		return element;
	}

	/** Status icon of a toast: PENDING gray hollow circle, ACCEPTED green circle, failure red diamond. */
	const TOAST_KINDS = { pending: 'pending', accepted: 'ok', failed: 'crit' };

	function renderToast(element, cls, title, statusText, detail) {
		if (!element) {
			element = document.createElement('div');
			element.innerHTML = '<div class="toast-head"><span class="toast-icon"></span><span class="toast-title"></span>'
				+ '<span class="toast-status"></span></div><div class="toast-detail"></div>';
			element.title = 'Kapatmak için tıklayın';
			element.addEventListener('click', () => element.remove());
			toastContainer.append(element);
		}
		element.className = `toast ${cls}`;
		Ui.setStatusIcon(element.querySelector('.toast-icon'), TOAST_KINDS[cls] ?? 'off', statusText);
		element.querySelector('.toast-title').textContent = title;
		element.querySelector('.toast-status').textContent = statusText;
		const detailEl = element.querySelector('.toast-detail');
		detailEl.textContent = detail ?? '';
		detailEl.hidden = !detail;
		return element;
	}

	// --- Alarms ------------------------------------------------------------------
	//
	// The full list is in the "Alarmlar" drawer; the first ALARM_STACK_SIZE are also stacked as
	// compact cards at the top right of the map, the rest as "+N". The top bar's badge counts them.

	const ALARM_STACK_SIZE = 3;
	/** The alarm Space would acknowledge now, marked in the lists. */
	let spaceTargetId = null;
	const alarmListEl = document.querySelector('.alarm-list');
	const alarmStackEl = document.querySelector('.alarm-stack');
	// The toasts end below the stack (map.css).
	new ResizeObserver(() => document.documentElement.style.setProperty('--alarm-stack-h', `${alarmStackEl.offsetHeight}px`))
		.observe(alarmStackEl);
	const alarmBadgeEl = document.querySelector('.alarm-badge');
	const alarmBadgeCountEl = alarmBadgeEl.querySelector('.alarm-badge-count');
	const railAlarmBadgeEl = document.querySelector('.rail-button[data-drawer="alarms"] .rail-badge');
	/** Events received while the alarm list is loading; applied after it so none is lost. */
	let pendingAlarmEvents = null;
	let alarmLoadId = 0;

	// The stack repeats the drawer's top; hidden while the drawer shows the whole list.
	Layout.onChange((drawer) => document.body.classList.toggle('alarms-open', drawer === 'alarms'));

	/**
	 * Replaces the alarm list with the server's active alarms. Events arriving in
	 * the meantime are buffered and applied afterwards. When loads overlap (start-up
	 * and STOMP (re)connect) only the newest one counts.
	 */
	function loadAlarms() {
		const loadId = ++alarmLoadId;
		pendingAlarmEvents ??= [];
		Auth.fetch(`/api/alarms?active=true&limit=${ALARM_FETCH_LIMIT}`)
			.then((response) => {
				if (!response.ok) {
					throw new Error(`HTTP ${response.status}`);
				}
				return response.json();
			})
			.then((list) => {
				if (loadId !== alarmLoadId) {
					return;
				}
				alarms.clear();
				list.filter((alarm) => !clearedAlarmIds.has(alarm.id)).forEach((alarm) => {
					alarms.set(alarm.id, alarm);
					if (alarm.severity === 'CRITICAL') {
						criticalSeenIds.add(alarm.id);
					}
				});
			})
			.catch((error) => console.error('Alarmlar alınamadı:', error))
			.finally(() => {
				if (loadId !== alarmLoadId) {
					return;
				}
				const events = pendingAlarmEvents;
				pendingAlarmEvents = null;
				events.forEach((event) => storeAlarm(event.alarm));
				alarmsChanged();
			});
	}

	function handleAlarmEvent(event) {
		if (pendingAlarmEvents) {
			pendingAlarmEvents.push(event);
			return;
		}
		storeAlarm(event.alarm);
		alarmsChanged();
	}

	function storeAlarm(alarm) {
		if (alarm.severity === 'CRITICAL') {
			criticalSeenIds.add(alarm.id);
		}
		if (!alarm.active) {
			clearedAlarmIds.add(alarm.id);
			alarms.delete(alarm.id);
			if (Conflict.latchesOnClear(alarm, criticalSeenIds.has(alarm.id))) {
				latchedAlarms.set(alarm.id, alarm);
			} else {
				latchedAlarms.delete(alarm.id);
			}
		} else if (!clearedAlarmIds.has(alarm.id)) {
			alarms.set(alarm.id, alarm);
		} else if (alarm.acknowledged) {
			// An acknowledgement sent with the clearing, arriving after it.
			latchedAlarms.delete(alarm.id);
		}
	}

	/**
	 * The cleared collision alarms to keep latched after a (re)load (Conflict.latchesOnLoad); latched ones that
	 * were acknowledged meanwhile (another page) go.
	 */
	function loadLatchedAlarms() {
		Auth.fetch(`/api/alarms?active=false&limit=${CONFLICT_FETCH_LIMIT}`)
			.then((response) => {
				if (!response.ok) {
					throw new Error(`HTTP ${response.status}`);
				}
				return response.json();
			})
			.then((list) => {
				const now = Date.now();
				list.filter((alarm) => alarm.type === Conflict.TYPE).forEach((alarm) => {
					clearedAlarmIds.add(alarm.id);
					if (alarm.acknowledged) {
						latchedAlarms.delete(alarm.id);
					} else if (Conflict.latchesOnLoad(alarm, now) && !latchedAlarms.has(alarm.id)) {
						latchedAlarms.set(alarm.id, alarm);
					}
				});
				alarmsChanged();
			})
			.catch((error) => console.error('Geçmiş çarpışma alarmları alınamadı:', error));
	}

	function alarmsChanged() {
		renderAlarms();
		drones.forEach((entry) => {
			if (entry.marker) {
				updateMarker(entry);
			}
			updateListItem(entry);
		});
		renderConflicts();
		renderDroneCard();
	}

	/** CRITICAL, WARNING or null: the drone's highest of the active alarms, those about a pair it is in included. */
	function highestAlarm(active, droneId) {
		let highest = null;
		for (const alarm of active.values()) {
			if (Conflict.involves(alarm, droneId)) {
				if (alarm.severity === 'CRITICAL') {
					return 'CRITICAL';
				}
				highest = alarm.severity;
			}
		}
		return highest;
	}

	/** The alarm Space acknowledges: the selected drone's first unacknowledged critical one, else the list's first. */
	function spaceTargetAlarm() {
		const open = [...alarms.values()]
			.filter((alarm) => alarm.severity === 'CRITICAL' && !alarm.acknowledged)
			.sort(compareAlarms);
		return open.find((alarm) => Conflict.involves(alarm, selectedDroneId)) ?? open[0] ?? null;
	}

	/** CRITICAL first, then newest first. */
	function compareAlarms(a, b) {
		const severity = (b.severity === 'CRITICAL') - (a.severity === 'CRITICAL');
		return severity || Date.parse(b.raisedAt) - Date.parse(a.raisedAt) || b.id - a.id;
	}

	function renderAlarms() {
		const sorted = [...alarms.values()].sort(compareAlarms);
		// Latched (cleared, unacknowledged) collision alarms after the active ones, newest first.
		const latched = [...latchedAlarms.values()].sort(compareAlarms);
		const shown = [...sorted, ...latched];
		spaceTargetId = spaceTargetAlarm()?.id ?? null;
		if (shown.length === 0) {
			alarmListEl.innerHTML = '<li class="empty">Aktif alarm yok</li>';
		} else {
			alarmListEl.replaceChildren(...shown.map((alarm) => createAlarmItem(alarm, false)));
		}

		const stacked = shown.slice(0, ALARM_STACK_SIZE).map((alarm) => createAlarmItem(alarm, true));
		const rest = shown.length - stacked.length;
		if (rest > 0) {
			const more = document.createElement('button');
			more.type = 'button';
			more.className = 'alarm-more';
			more.textContent = `+${rest} ALARM DAHA`;
			more.title = 'Tüm alarmlar';
			more.addEventListener('click', () => Layout.open('alarms'));
			stacked.push(more);
		}
		alarmStackEl.replaceChildren(...stacked);
		alarmStackEl.hidden = shown.length === 0;

		const hasCritical = sorted.some((alarm) => alarm.severity === 'CRITICAL');
		[alarmBadgeEl, railAlarmBadgeEl].forEach((element) => {
			element.classList.toggle('has-critical', hasCritical);
			element.classList.toggle('has-warning', !hasCritical && sorted.length > 0);
		});
		alarmBadgeCountEl.textContent = sorted.length;
		alarmBadgeEl.title = sorted.length === 0 ? 'Aktif alarm yok' : `${sorted.length} aktif alarm`;
		railAlarmBadgeEl.hidden = sorted.length === 0;
		railAlarmBadgeEl.textContent = sorted.length;
	}

	/** One alarm of the drawer, or (compact) of the stack at the top right. */
	function createAlarmItem(alarm, compact) {
		const pair = Conflict.isPair(alarm);
		// A cleared collision alarm waiting for its acknowledgement (latchedAlarms).
		const latched = !alarms.has(alarm.id) && latchedAlarms.has(alarm.id);
		const item = document.createElement(compact ? 'div' : 'li');
		item.className = `alarm-item severity-${alarm.severity.toLowerCase()}${compact ? ' compact' : ''}`;
		// Only an unacknowledged critical alarm blinks (DESIGN.md 2); a latched one has passed.
		item.classList.toggle('blink', alarm.severity === 'CRITICAL' && !alarm.acknowledged && !latched);
		item.classList.toggle('selected-target', alarm.id === spaceTargetId);
		item.classList.toggle('latched', latched);
		item.dataset.raisedAt = alarm.raisedAt;
		item.dataset.alarmId = alarm.id;
		if (pair) {
			item.dataset.pair = '';
		}
		const severityLabel = ALARM_SEVERITY_LABELS[alarm.severity] ?? alarm.severity;
		const goTo = pair ? 'İki İHA\'yı kadraja al' : 'İHA\'yı seç ve git';
		item.innerHTML = `<span class="alarm-title" title="${view.replay ? `Canlı alarm. Canlıya dön: ${goTo}` : goTo}">${
			view.replay ? '<span class="pill">CANLI</span>' : ''}${Ui.statusIcon(Ui.SEVERITY_KINDS[alarm.severity], severityLabel)}<span class="alarm-title-text"></span></span>`
			+ '<span class="alarm-severity"></span>'
			+ '<span class="alarm-message"></span><span class="alarm-duration"></span><span class="alarm-action"></span>';

		const title = item.querySelector('.alarm-title');
		title.addEventListener('click', () => {
			// The alarm is about now: its drone is not where the replay shows it.
			replay.exit();
			selectDrone(alarm.droneId);
			if (pair) {
				focusPair(alarm.droneId, alarm.peerDroneId);
			} else {
				focusDrone(alarm.droneId);
			}
		});
		const severityEl = item.querySelector('.alarm-severity');
		severityEl.textContent = latched ? 'GEÇTİ' : Ui.upper(severityLabel);
		if (latched) {
			severityEl.title = `${severityLabel} alarm kapandı; onaylanana kadar listede kalır`;
		}
		if (pair) {
			renderPairTexts(item, alarm, latched, Date.now());
		} else {
			title.querySelector('.alarm-title-text').textContent =
				`${label(alarm.droneId)} · ${ALARM_TYPE_LABELS[alarm.type] ?? alarm.type}`;
			const message = item.querySelector('.alarm-message');
			message.textContent = alarm.message;
			message.title = alarm.message;
		}
		updateAlarmDuration(item);

		const action = item.querySelector('.alarm-action');
		if (alarm.acknowledged) {
			action.innerHTML = '<span class="alarm-acked">Onaylandı</span>';
		} else {
			const button = document.createElement('button');
			button.type = 'button';
			button.className = 'alarm-ack ghost';
			button.textContent = 'ONAYLA';
			const roleBlock = Auth.need('OPERATOR');
			button.disabled = acknowledging.has(alarm.id) || roleBlock !== null;
			if (roleBlock !== null) {
				button.title = roleBlock;
			} else if (button.disabled) {
				button.title = ACKNOWLEDGING;
			} else if (alarm.id === spaceTargetId) {
				button.title = 'Onayla (Space)';
			}
			button.addEventListener('click', () => acknowledgeAlarm(alarm.id));
			action.append(button);
		}
		return item;
	}

	/**
	 * A pair alarm's title and detail line from the live conflict (Conflict.title / detail): live seconds, or none
	 * without a feed; the stored message when there is no live geometry. The full stored text stays in the tooltip.
	 */
	function renderPairTexts(item, alarm, latched, nowMs) {
		const conflict = latched ? undefined : liveConflict(alarm.id);
		const titleEl = item.querySelector('.alarm-title-text');
		const titleText = Conflict.title(alarm, conflict, label, latched);
		if (titleEl.textContent !== titleText) {
			// "IHA-1 ↔ IHA-2 · Çarpışma riski" and the live part (" 18 sn", " · geçiyor") in mono tabular figures.
			const base = Conflict.title(alarm, undefined, label, true);
			const name = document.createElement('span');
			name.className = 'alarm-title-name';
			name.textContent = base;
			const time = document.createElement('span');
			time.className = 'alarm-time';
			time.textContent = titleText.slice(base.length);
			titleEl.replaceChildren(name, time);
			titleEl.classList.add('has-time');
		}
		const message = item.querySelector('.alarm-message');
		const text = Conflict.detail(conflict, nowMs) ?? alarm.message;
		if (message.textContent !== text) {
			message.textContent = text;
		}
		message.title = text === alarm.message ? text : `${text}\nAlarm açıldığında: ${alarm.message}`;
		message.classList.toggle('is-stale', Boolean(conflict?.stale));
	}

	function updateAlarmDuration(item) {
		const elapsedMs = Math.max(0, Date.now() - Date.parse(item.dataset.raisedAt));
		item.querySelector('.alarm-duration').textContent = formatDuration(elapsedMs);
	}

	function updateAlarmDurations() {
		document.querySelectorAll('.alarm-item').forEach(updateAlarmDuration);
	}

	/** Ids of alarms whose acknowledgement is on its way; their buttons stay disabled meanwhile. */
	const acknowledging = new Set();
	const ACKNOWLEDGING = 'Onay gönderiliyor';

	function acknowledgeAlarm(alarmId) {
		if (acknowledging.has(alarmId)) {
			return;
		}
		if (Auth.need('OPERATOR') !== null) {
			// By the Space key; the button is off.
			showToast('failed', 'Alarm', 'Onaylanamadı', Auth.need('OPERATOR'), TOAST_FAILED_MS);
			return;
		}
		acknowledging.add(alarmId);
		const buttons = () => document.querySelectorAll(`.alarm-item[data-alarm-id="${alarmId}"] .alarm-ack`);
		buttons().forEach((b) => {
			b.disabled = true;
			b.title = ACKNOWLEDGING;
		});
		Auth.fetch(`/api/alarms/${alarmId}/ack`, { method: 'POST' })
			.then((response) => {
				return response.json().catch(() => null).then((body) => {
					if (!response.ok) {
						throw new Error(body?.detail ?? `HTTP ${response.status}`);
					}
					return body;
				});
			})
			// The ACKNOWLEDGED event carries the same change; applying the response
			// right away keeps the panel correct even if the event is missed.
			.then((alarm) => handleAlarmEvent({ event: 'ACKNOWLEDGED', alarm }))
			.catch((error) => {
				console.error('Alarm onaylanamadı:', error);
				showToast('failed', 'Alarm', 'Onaylanamadı', error.message, TOAST_FAILED_MS);
				buttons().forEach((b) => {
					b.disabled = false;
					b.title = '';
				});
			})
			.finally(() => acknowledging.delete(alarmId));
	}

	// --- Collision warnings between two drones ---------------------------------------
	//
	// The core sends /topic/conflicts once a second while a pair has an active COLLISION_RISK alarm, then one empty
	// list. The alarm itself comes on /topic/alarms; this only adds its live geometry.

	/** The live conflict of an alarm, or undefined while there is no feed (an old second is never shown as live). */
	function liveConflict(alarmId) {
		return conflictFeedLive() ? conflictsById.get(alarmId) : undefined;
	}

	/** Connected, and the list is either empty or fresh: the core sends it every second while it has entries. */
	function conflictFeedLive() {
		return stompConnected && (conflicts.length === 0 || Date.now() - conflictsAt < CONFLICT_FEED_TIMEOUT_MS);
	}

	function handleConflicts(list) {
		conflicts = Array.isArray(list) ? list : [];
		conflictsById = Conflict.byAlarm(conflicts);
		conflictsAt = Date.now();
		refreshConflicts();
	}

	function loadConflicts() {
		Auth.fetch('/api/conflicts')
			.then((response) => {
				if (!response.ok) {
					throw new Error(`HTTP ${response.status}`);
				}
				return response.json();
			})
			.then(handleConflicts)
			.catch((error) => console.error('Çarpışma uyarıları alınamadı:', error));
	}

	/** Every second and on every list: the cards' live texts, the map and the selected drone's line. */
	function refreshConflicts() {
		const now = Date.now();
		document.querySelectorAll('.alarm-item[data-pair]').forEach((item) => {
			const id = Number(item.dataset.alarmId);
			const alarm = alarms.get(id) ?? latchedAlarms.get(id);
			if (alarm) {
				renderPairTexts(item, alarm, !alarms.has(id), now);
			}
		});
		renderConflicts();
		renderConflictLine();
	}

	/**
	 * The pairs with an active alarm on the map (Conflict.drawable): a 1.5 px line between the drones in the
	 * severity's color with "790 m · Δ6 m" in its middle; before the closest approach also a dashed line from each
	 * drone to its predicted position and a hollow diamond between them, "Tahmini yaklaşma 18 sn · 35 m / 5 m".
	 * Faded with stale data. No blinking, no fill.
	 */
	function renderConflicts() {
		drawConflicts(live, conflictFeedLive() ? conflicts : [], Date.now());
	}

	/** @param nowMs the source's own time, for the age of stale data */
	function drawConflicts(source, list, nowMs) {
		const shown = new Set();
		source.conflictsShown = [];
		for (const conflict of Conflict.drawable(list, source.alarms)) {
			const from = positionOf(source.drones.get(conflict.droneId)?.state ?? {});
			const to = positionOf(source.drones.get(conflict.peerDroneId)?.state ?? {});
			if (from && to) {
				drawConflict(source, conflict, from, to, nowMs);
				shown.add(conflict.alarmId);
				source.conflictsShown.push({ conflict, severity: source.alarms.get(conflict.alarmId)?.severity ?? conflict.severity,
					nowMs });
			}
		}
		for (const [alarmId, drawing] of source.conflictDrawings) {
			if (!shown.has(alarmId)) {
				Object.values(drawing).forEach((layer) => layer && source.conflictLayer.removeLayer(layer));
				source.conflictDrawings.delete(alarmId);
			}
		}
	}

	function drawConflict({ alarms: active, conflictLayer, conflictDrawings }, conflict, from, to, nowMs) {
		const severity = active.get(conflict.alarmId)?.severity ?? conflict.severity;
		const color = Ui.color(severity === 'CRITICAL' ? '--crit' : '--warn');
		const fade = conflict.stale ? STALE_OPACITY : 1;
		const common = { interactive: false, pane: 'vectors' };
		const lineStyle = { color, weight: 1.5, opacity: 0.95 * fade };
		const dashStyle = { color, weight: 1.5, opacity: 0.85 * fade, dashArray: '5 5' };
		const labelClass = `conflict-label ${severity === 'CRITICAL' ? 'crit' : 'warn'}${conflict.stale ? ' is-stale' : ''}`;
		const middle = L.latLng((from.lat + to.lat) / 2, (from.lng + to.lng) / 2);
		let drawing = conflictDrawings.get(conflict.alarmId);
		if (!drawing) {
			drawing = {
				line: L.polyline([from, to], { ...lineStyle, ...common }).addTo(conflictLayer),
				label: L.marker(middle, { icon: CONFLICT_ANCHOR_ICON, interactive: false, keyboard: false })
					.addTo(conflictLayer),
				dash1: null,
				dash2: null,
				mark: null,
			};
			drawing.label.bindTooltip('', { permanent: true, direction: 'top', offset: [0, -4], className: labelClass });
			conflictDrawings.set(conflict.alarmId, drawing);
		} else {
			drawing.line.setLatLngs([from, to]).setStyle(lineStyle);
			drawing.label.setLatLng(middle);
		}
		setTooltip(drawing.label, Conflict.lineLabel(conflict, nowMs), labelClass);

		if (!Conflict.showsApproach(conflict)) {
			['dash1', 'dash2', 'mark'].forEach((key) => {
				if (drawing[key]) {
					conflictLayer.removeLayer(drawing[key]);
					drawing[key] = null;
				}
			});
			return;
		}
		const cpa1 = L.latLng(conflict.cpa1.lat, conflict.cpa1.lon);
		const cpa2 = L.latLng(conflict.cpa2.lat, conflict.cpa2.lon);
		const point = Conflict.approachPoint(conflict);
		const at = L.latLng(point.lat, point.lon);
		if (!drawing.mark) {
			drawing.dash1 = L.polyline([from, cpa1], { ...dashStyle, ...common }).addTo(conflictLayer);
			drawing.dash2 = L.polyline([to, cpa2], { ...dashStyle, ...common }).addTo(conflictLayer);
			drawing.mark = L.marker(at, { icon: CONFLICT_ICONS[severity] ?? CONFLICT_ICONS.WARNING, interactive: false,
				keyboard: false }).addTo(conflictLayer);
			drawing.mark.bindTooltip('', { permanent: true, direction: 'right', offset: [10, 0], className: labelClass });
		} else {
			drawing.dash1.setLatLngs([from, cpa1]).setStyle(dashStyle);
			drawing.dash2.setLatLngs([to, cpa2]).setStyle(dashStyle);
			drawing.mark.setLatLng(at);
			drawing.mark.setIcon(CONFLICT_ICONS[severity] ?? CONFLICT_ICONS.WARNING);
		}
		drawing.mark.setOpacity(fade);
		setTooltip(drawing.mark, Conflict.approachLabel(conflict, nowMs), labelClass);
	}

	/** A permanent tooltip's text and class, changed only when they differ (no flicker). */
	function setTooltip(marker, text, className) {
		const tooltip = marker.getTooltip();
		const html = Ui.escapeHtml(text);
		if (tooltip.getContent() !== html) {
			tooltip.setContent(html);
		}
		if (tooltip.options.className !== className) {
			tooltip.options.className = className;
			const element = tooltip.getElement();
			if (element) {
				element.className = `leaflet-tooltip ${className} leaflet-zoom-animated leaflet-tooltip-${tooltip.options.direction}`;
			}
		}
	}

	/** Both drones of a pair in view; the one alone when the other has no position. */
	function focusPair(droneId, peerDroneId) {
		if (view3d.focusDrones([droneId, peerDroneId])) {
			return;
		}
		const a = view.drones.get(droneId)?.marker;
		const b = view.drones.get(peerDroneId)?.marker;
		if (!a || !b) {
			focusDrone(a ? droneId : peerDroneId);
			return;
		}
		map.flyToBounds(L.latLngBounds([a.getLatLng(), b.getLatLng()]).pad(0.4), { maxZoom: 17 });
	}

	/**
	 * The selected drone card's line under the tiles: "Çarpışma riski: IHA-2 · 18 sn" in the severity's text color,
	 * for its most urgent pair alarm; takes no room without one.
	 */
	function renderConflictLine() {
		const element = card.conflict;
		if (!element) {
			return;
		}
		const droneId = selectedDroneId;
		const pairAlarms = droneId == null ? [] : [...view.alarms.values()]
			.filter((alarm) => alarm.type === Conflict.TYPE && Conflict.isPair(alarm) && Conflict.involves(alarm, droneId))
			.sort((a, b) => ((b.severity === 'CRITICAL') - (a.severity === 'CRITICAL'))
				|| (liveConflict(a.id)?.tCpaS ?? Infinity) - (liveConflict(b.id)?.tCpaS ?? Infinity));
		const alarm = pairAlarms[0];
		element.hidden = !alarm;
		if (!alarm) {
			return;
		}
		// No prediction is recorded, so a replay gives no seconds (3d-gorunum.md 2.6).
		const line = (a) => Conflict.cardLine(a, view.replay ? undefined : liveConflict(a.id), droneId, label);
		const text = line(alarm) + (view.replay ? ' · tekrarda tahmin yok' : '')
			+ (pairAlarms.length > 1 ? ` (+${pairAlarms.length - 1})` : '');
		if (element.textContent !== text) {
			element.textContent = text;
		}
		element.className = `card-conflict ${alarm.severity === 'CRITICAL' ? 'crit-text' : 'warn-text'}`;
		element.title = pairAlarms.map(line).join('\n');
	}

	// --- Replay (replay.js) ----------------------------------------------------------
	//
	// Drawn from the session of replay-logic.js into the `replayed` source, which takes the live one's place on the map.

	/** The live view to come back to: { center, zoom, droneId }. */
	let savedView = null;
	/** The map is moved to the recorded tracks once, unless the operator already went to a drone or a mark. */
	let replayFitted = false;
	const trailClearEl = document.querySelector('.trail-clear');

	function enterReplay(session) {
		if (view === live) {
			savedView = { center: map.getCenter(), zoom: map.getZoom(), droneId: selectedDroneId, view3d: view3d.view() };
			cancelPendingCommand();
			geofences.cancelDrawing();
		}
		selectDrone(null);
		clearReplay();
		showSource(replayed);
		replayFitted = false;
		session.summary().drones.forEach(({ droneId }) => {
			const entry = createEntry(replayed, droneId);
			entry.state = { droneId, replay: true, linkStatus: 'LOST', ageMs: null, position: null };
			const line = { color: droneColor(droneId), interactive: false, lineCap: 'round', lineJoin: 'round' };
			// The whole recorded way, faint, under the trail flown so far.
			entry.path = L.polyline([], { ...line, weight: 1.5, opacity: 0.3 }).addTo(replayed.trailLayer);
			entry.trail = L.polyline([], { ...line, weight: 3, opacity: TRAIL_OPACITY }).addTo(replayed.trailLayer);
		});
		updateFleetSummary();
	}

	/** Which zones of the replay are on the map. */
	let replayZonesKey = null;

	function leaveReplay() {
		selectDrone(null);
		replayZonesKey = null;
		geofences.setReplay(null);
		showSource(live);
		clearReplay();
		map.setView(savedView.center, savedView.zoom, { animate: false });
		view3d.showView(savedView.view3d ?? { lat: savedView.center.lat, lon: savedView.center.lng, zoom: savedView.zoom });
		if (drones.has(savedView.droneId)) {
			selectDrone(savedView.droneId);
		}
		savedView = null;
	}

	function clearReplay() {
		['trailLayer', 'routeLayer', 'vectorLayer', 'conflictLayer', 'markerLayer']
			.forEach((name) => replayed[name].clearLayers());
		replayed.drones.clear();
		replayed.alarms.clear();
		replayed.conflictDrawings.clear();
		replayed.conflictsShown = [];
		replayed.listEl.replaceChildren();
	}

	/** Puts the source on the map and into the list, and tells everything that says or blocks something by it. */
	function showSource(source) {
		view.root.remove();
		view = source;
		view.root.addTo(map);
		// The strip and the time bar take their room from the map (map.css, body.replay).
		map.invalidateSize({ animate: false });
		[live, replayed].forEach(({ listEl }) => {
			listEl.hidden = listEl !== view.listEl;
		});
		missions.setMapVisible(!view.replay);
		trailClearEl.disabled = view.replay;
		trailClearEl.title = view.replay ? 'Tekrarda izler kayıttan çizilir, temizlenmez' : '';
		redrawMarkers();
		renderFenceLayer();
		updateFleetSummary();
		updateCommandControls();
		renderAlarms();
		missions.refreshBlock();
		operations.refreshBlock();
		geofences.refreshBlock();
		view3d.sourceChanged();
		view3d.refreshBlock();
	}

	/** The playhead moved. full: also what need not follow every frame (symbols, list, trails, routes, card). */
	function showReplayFrame(session, full) {
		const { t, states, alarms: active, conflicts: pairs } = session.snapshot();
		if (full) {
			replayed.alarms.clear();
			active.forEach((alarm, id) => replayed.alarms.set(id, alarm));
			const zones = session.zonesAt();
			const key = JSON.stringify(zones.map(({ id, active: on, validUntil }) => [id, on, validUntil]));
			if (key !== replayZonesKey) {
				replayZonesKey = key;
				geofences.setReplay(zones);
			}
		}
		states.forEach((state, droneId) => {
			const entry = replayed.drones.get(droneId) ?? createEntry(replayed, droneId);
			// null: not in the operation at this moment.
			entry.state = state ?? { droneId, replay: true, outside: true, linkStatus: 'LOST', ageMs: null, position: null };
			const latLng = positionOf(entry.state);
			if (!latLng && entry.marker) {
				replayed.markerLayer.removeLayer(entry.marker);
				entry.marker = null;
				entry.symbolKey = null;
			} else if (latLng && !entry.marker) {
				createMarker(entry, latLng);
				updateMarker(entry);
			} else if (latLng) {
				entry.marker.setLatLng(latLng);
			}
			updateVector(entry);
			view3d.push(entry.state);
			if (!full) {
				return;
			}
			if (entry.marker) {
				updateMarker(entry);
			}
			updateListItem(entry);
			entry.trail?.setLatLngs(session.trail(droneId, trailDurationMs))
				.setStyle({ opacity: isStale(entry.state) ? TRAIL_OPACITY * STALE_OPACITY : TRAIL_OPACITY });
			drawReplayRoute(entry, session);
			drawReplayHome(entry, session);
		});
		drawConflicts(replayed, pairs, t);
		if (full) {
			updateFleetSummary();
			updateCommandControls();
			renderDroneCard();
			view3d.refresh();
		}
	}

	/** More of the tracks arrived. */
	function showReplayData(session) {
		const { from, to } = session.summary();
		replayDataVersion++;
		const all = L.latLngBounds([]);
		replayed.drones.forEach((entry, droneId) => {
			const pieces = session.path(droneId, from, to);
			entry.path?.setLatLngs(pieces);
			pieces.forEach((piece) => piece.forEach((point) => all.extend(point)));
		});
		if (!replayFitted && session.isOverviewLoaded() && all.isValid()) {
			replayFitted = true;
			map.fitBounds(all, { paddingTopLeft: [Layout.coveredLeftPx(map.getContainer()) + 40, 40],
				paddingBottomRight: [40, 40], maxZoom: 16, animate: false });
			focusPlaces([all.getSouthWest(), all.getNorthEast()].map((p) => ({ lat: p.lat, lon: p.lng })));
		}
	}

	/** A mark of the timeline: its drones in view, the lower number selected (as a click on a live alarm does). */
	function focusReplayMarker(session, droneIds) {
		if (droneIds.length === 0) {
			return;
		}
		replayFitted = true;
		selectDrone(droneIds[0]);
		if (droneIds.length > 1) {
			focusPair(droneIds[0], droneIds[1]);
		} else {
			focusDrone(droneIds[0]);
		}
	}

	/**
	 * The planned route the drone was flying (DESIGN.md 6): the active leg solid, the coming ones dashed, the flown ones
	 * faded; numbered points only for the selected drone. A GOTO is its target alone.
	 */
	function drawReplayRoute(entry, session) {
		const { droneId, outside, status } = entry.state;
		const route = outside ? null : session.routeAt(droneId);
		const selected = droneId === selectedDroneId;
		const key = route && `${route.commandId}|${route.from}|${status?.missionSeq ?? ''}|${selected}`;
		if (entry.routeKey === key) {
			return;
		}
		entry.routeKey = key;
		if (entry.route) {
			replayed.routeLayer.removeLayer(entry.route);
			entry.route = null;
		}
		if (!route) {
			return;
		}
		entry.route = L.layerGroup().addTo(replayed.routeLayer);
		const color = droneColor(droneId);
		const styles = {
			active: { weight: 2.5, opacity: 0.95 },
			next: { weight: 1.5, opacity: 0.8, dashArray: '6 4' },
			done: { weight: 1.5, opacity: 0.3 },
		};
		ReplayLogic.routeLegs(route, status?.missionSeq ?? null).forEach(({ from, to, kind }) => {
			L.polyline([route.waypoints[from].slice(0, 2), route.waypoints[to].slice(0, 2)],
				{ ...styles[kind], color, interactive: false }).addTo(entry.route);
		});
		if (route.type === 'GOTO') {
			createTargetMarker(droneId, L.latLng(route.waypoints[0][0], route.waypoints[0][1]), entry.route);
		} else if (selected) {
			route.waypoints.forEach((point, i) => {
				L.marker(point.slice(0, 2), { interactive: false, keyboard: false, zIndexOffset: -500, icon: L.divIcon({
					className: 'mission-point-marker', html: `<div class="mission-point">${i + 1}</div>`,
					iconSize: [22, 22], iconAnchor: [11, 11],
				}) }).addTo(entry.route);
			});
		}
	}

	function drawReplayHome(entry, session) {
		const { droneId, outside } = entry.state;
		const home = outside ? null : session.homeAt(droneId);
		const key = home && `${home.lat}|${home.lon}`;
		if (entry.homeKey === key) {
			return;
		}
		entry.homeKey = key;
		if (entry.home) {
			replayed.routeLayer.removeLayer(entry.home);
			entry.home = null;
		}
		if (home) {
			entry.home = L.marker([home.lat, home.lon], { keyboard: false, zIndexOffset: -1000,
				title: `${label(droneId)} · kalkış noktası (home)`,
				icon: L.divIcon({ className: 'home-mark', html: icon('home'), iconSize: [16, 16], iconAnchor: [8, 8] }),
			}).addTo(replayed.routeLayer);
		}
	}

	// --- Trails ------------------------------------------------------------------

	/**
	 * Adds the position unless it is within TRAIL_MIN_DISTANCE_M of the last point.
	 * Every broadcast repeats the current position, so this also keeps repeats out.
	 * Times are this browser's receive times, so the trail duration does not depend
	 * on the drone's clock.
	 */
	function addTrailPoint(entry, latLng) {
		const now = Date.now();
		const segment = entry.segments.at(-1);
		const last = segment?.points.at(-1);
		if (!last || last.latLng.distanceTo(latLng) >= TRAIL_MIN_DISTANCE_M) {
			// The altitude is for the 3D view, which draws the same trail.
			const point = { latLng, altRel: entry.state.position.altRel ?? null, time: now };
			if (!segment || now - segment.startedAt >= TRAIL_SEGMENT_MS) {
				// The new piece starts at the previous piece's last point, so the trail stays connected.
				startSegment(entry, last ? [last, point] : [point], now);
			} else {
				segment.points.push(point);
				segment.line.addLatLng(latLng);
			}
		}
		pruneTrail(entry, now);
	}

	/** A stale drone's trail is faded like its symbol. */
	function trailOpacity(entry) {
		return isStale(entry.state) ? TRAIL_OPACITY * STALE_OPACITY : TRAIL_OPACITY;
	}

	function restyleTrail(entry) {
		const opacity = trailOpacity(entry);
		entry.segments.forEach((segment) => segment.line.setStyle({ opacity }));
	}

	function startSegment(entry, points, now) {
		const line = L.polyline(points.map((p) => p.latLng), {
			color: droneColor(entry.state.droneId),
			weight: 3,
			opacity: trailOpacity(entry),
			lineCap: 'round',
			lineJoin: 'round',
			interactive: false,
		}).addTo(live.trailLayer);
		// Does nothing while the trails are hidden; showing them again re-adds the
		// pieces in creation order, which is also oldest to newest.
		line.bringToFront();
		entry.segments.push({ line, points, startedAt: now });
	}

	/**
	 * Drops points older than the selected duration and, beyond TRAIL_MAX_POINTS,
	 * the oldest ones. Pieces left without points are removed from the map.
	 */
	function pruneTrail(entry, now) {
		const cutoff = now - trailDurationMs;
		let excess = entry.segments.reduce((sum, s) => sum + s.points.length, 0) - TRAIL_MAX_POINTS;
		while (entry.segments.length > 0) {
			const segment = entry.segments[0];
			let drop = 0;
			while (drop < segment.points.length && (segment.points[drop].time < cutoff || excess > 0)) {
				drop++;
				excess--;
			}
			if (drop === 0) {
				return;
			}
			if (drop === segment.points.length) {
				live.trailLayer.removeLayer(segment.line);
				entry.segments.shift();
				continue;
			}
			segment.points.splice(0, drop);
			segment.line.setLatLngs(segment.points.map((p) => p.latLng));
			return;
		}
	}

	function pruneAllTrails() {
		const now = Date.now();
		drones.forEach((entry) => pruneTrail(entry, now));
	}

	function clearAllTrails() {
		drones.forEach((entry) => {
			entry.segments.forEach((segment) => live.trailLayer.removeLayer(segment.line));
			entry.segments = [];
		});
	}

	function droneColor(droneId) {
		const count = DRONE_COLOR_TOKENS.length;
		return Ui.color(DRONE_COLOR_TOKENS[((droneId - 1) % count + count) % count]);
	}

	// --- Helpers -----------------------------------------------------------------

	function label(droneId) {
		return `IHA-${droneId}`;
	}

	function positionOf(state) {
		const lat = state.position?.lat;
		const lon = state.position?.lon;
		return lat == null || lon == null ? null : L.latLng(lat, lon);
	}

	function formatNumber(value, digits) {
		return value == null ? null : value.toLocaleString('tr-TR', {
			minimumFractionDigits: digits,
			maximumFractionDigits: digits,
		});
	}

	/** "850 m" or "1,8 km". */
	function formatDistance(metres) {
		return metres < 1000 ? `${Math.round(metres)} m` : `${formatNumber(metres / 1000, 1)} km`;
	}

	/** "~45 sn" or "~2 dk 20 sn". */
	function formatEta(seconds) {
		const total = Math.max(0, Math.round(seconds));
		const minutes = Math.floor(total / 60);
		const rest = total % 60;
		return minutes === 0 ? `~${rest} sn` : `~${minutes} dk ${rest} sn`;
	}

	/** For example "45 sn", "3 dk 05 sn", "1 sa 02 dk". */
	function formatDuration(ms) {
		const totalSeconds = Math.floor(ms / 1000);
		const hours = Math.floor(totalSeconds / 3600);
		const minutes = Math.floor((totalSeconds % 3600) / 60);
		const seconds = totalSeconds % 60;
		const pad = (n) => String(n).padStart(2, '0');
		if (hours > 0) {
			return `${hours} sa ${pad(minutes)} dk`;
		}
		if (minutes > 0) {
			return `${minutes} dk ${pad(seconds)} sn`;
		}
		return `${seconds} sn`;
	}

	function round7(value) {
		return Math.round(value * 1e7) / 1e7;
	}

	// --- Data --------------------------------------------------------------------

	setInterval(pruneAllTrails, TRAIL_PRUNE_INTERVAL_MS);
	setInterval(updateAlarmDurations, ALARM_DURATION_REFRESH_MS);
	// The live seconds, the stale age and a lost feed (CONFLICT_FEED_TIMEOUT_MS) show without a new message.
	setInterval(() => {
		if (conflicts.length > 0 || live.conflictDrawings.size > 0) {
			refreshConflicts();
		}
	}, ALARM_DURATION_REFRESH_MS);
	loadAlarms();
	loadLatchedAlarms();
	geofences.load();
	missions.load();
	operations.load();
	// The report's "TEKRAR İZLE" link: index.html?replay=<operation id>.
	const replayParam = Number(new URLSearchParams(location.search).get('replay'));
	if (Number.isInteger(replayParam) && replayParam > 0) {
		replay.start(replayParam).catch((error) =>
			showToast('failed', 'Uçuş tekrarı', 'Açılamadı', error.message, TOAST_FAILED_MS));
	}

	Auth.fetch('/api/sim/status')
		.then((response) => (response.ok ? response.json() : null))
		.then((status) => {
			if (status?.enabled) {
				Layout.setSimulation(true);
			}
		})
		.catch((error) => console.error('Simülasyon durumu alınamadı:', error));

	Auth.fetch('/api/drones')
		.then((response) => {
			if (!response.ok) {
				throw new Error(`HTTP ${response.status}`);
			}
			return response.json();
		})
		.then((states) => states.forEach(update))
		.catch((error) => console.error('İlk durum alınamadı:', error));

	// What the role allows is known only now.
	Auth.onUser(() => {
		missions.refreshBlock();
		operations.refreshBlock();
		geofences.refreshBlock();
		view3d?.refreshBlock();
		updateCommandControls();
		renderAlarms();
	});

	setConnection('connecting');
	const client = new StompJs.Client({
		brokerURL: `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws`,
		reconnectDelay: RECONNECT_DELAY_MS,
		beforeConnect: () => {
			client.connectHeaders = Auth.csrfHeaders();
		},
		onConnect: () => {
			setConnection('connected');
			stompConnected = true;
			client.subscribe('/topic/drones', (message) => JSON.parse(message.body).forEach(update));
			client.subscribe('/topic/alarms', (message) => handleAlarmEvent(JSON.parse(message.body)));
			client.subscribe('/topic/conflicts', (message) => handleConflicts(JSON.parse(message.body)));
			client.subscribe('/topic/commands', (message) => handleCommandEvent(JSON.parse(message.body)));
			client.subscribe('/topic/geofences', (message) => geofences.setCollection(JSON.parse(message.body)));
			client.subscribe('/topic/fence', (message) => handleFenceStatus(JSON.parse(message.body)));
			client.subscribe('/topic/missions', (message) => missions.setChanged(JSON.parse(message.body)));
			client.subscribe('/topic/operations', (message) => operations.handleMessage(JSON.parse(message.body)));
			// Events sent while disconnected were missed, so the lists are reloaded on every (re)connect.
			loadAlarms();
			loadLatchedAlarms();
			loadConflicts();
			geofences.load();
			missions.load();
			operations.load();
			drones.forEach((entry, droneId) => loadFenceStatus(droneId));
		},
		onWebSocketClose: () => {
			setConnection('disconnected');
			// No feed: the pair cards lose their seconds and the map its lines (Conflict.title).
			stompConnected = false;
			refreshConflicts();
			// The core closes it when the session ends: then this goes to the login page.
			Auth.check();
		},
		onStompError: (frame) => {
			console.error('STOMP hatası:', frame.headers.message, frame.body);
			setConnection('disconnected');
		},
	});
	client.activate();
})();
