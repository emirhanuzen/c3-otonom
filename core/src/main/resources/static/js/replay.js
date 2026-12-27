'use strict';

/*
 * The flight replay on the map page, used by map.js through window.OtonomReplay.attach(hooks): the strip above the map,
 * the time bar below it, the top bar's TEKRAR badge and clock, the replay's keys, and the loading of the recorded
 * tracks. The replay itself (clock, interpolation, what to load, the marks) is replay-logic.js; what it shows on the map
 * is drawn by map.js, from the session handed to its hooks.
 *
 * Read only (docs/design/3d-gorunum.md 3.5): GET requests alone, no command, nothing on the WebSocket. The live state goes
 * on being received while a replay is open, and the live alarms stay on the page.
 *
 * Keys, only while a replay is open: P play / pause, left / right 10 s (with Shift 60 s), [ and ] the speed. Space stays
 * with the live critical alarm.
 */
window.OtonomReplay = (() => {
	const Logic = window.OtonomReplayLogic;
	const Ui = window.OtonomUi;
	const Layout = window.OtonomLayout;
	const formatElapsed = window.OtonomOperationLogic.formatElapsed;
	/** Why a command cannot be given now; every blocked control says it. */
	const COMMAND_BLOCK = 'Tekrar modunda komut verilemez — CANLIYA DÖN';
	/** Everything but the drones' positions (card, list, trails, clock) is refreshed this often while playing. */
	const FULL_FRAME_MS = 200;
	/** Loading, errors and a running operation's end are looked after this often. */
	const PUMP_MS = 250;
	const EVENT_LIMIT = 1000;

	/** Rejects with the ProblemDetail's detail as the message. */
	async function getJson(url) {
		let response;
		try {
			response = await fetch(url);
		} catch {
			throw new Error('Sunucuya ulaşılamadı');
		}
		let answer = null;
		try {
			answer = await response.json();
		} catch {
			// No JSON body; the HTTP status says enough.
		}
		if (!response.ok || answer === null) {
			throw new Error(answer?.detail ?? `HTTP ${response.status}`);
		}
		return answer;
	}

	const timeText = (ms) => new Date(ms).toLocaleTimeString('tr-TR', { hour12: false });
	const dateText = (ms) => new Date(ms).toLocaleDateString('tr-TR', { day: '2-digit', month: '2-digit', year: 'numeric' });

	/**
	 * hooks.onEnter(session), hooks.onExit(): the map turns to the replay and back to the live state.
	 * hooks.onFrame(session, full): the playhead moved; full: also the slower parts (card, list, trails).
	 * hooks.onData(session): more of the tracks was loaded, or a running operation went on.
	 * hooks.onMarker(session, droneIds): a mark was clicked, after the playhead went there.
	 * hooks.droneLabel(id), hooks.alarmTypeLabel(type).
	 */
	function attach(hooks) {
		const stripEl = document.querySelector('.replay-strip');
		const nameEl = stripEl.querySelector('.replay-name');
		const noteEl = stripEl.querySelector('.replay-note');
		const barEl = document.querySelector('.replay-bar');
		const playEl = barEl.querySelector('.replay-play');
		const speedButtons = [...barEl.querySelectorAll('[data-speed]')];
		const clockEl = barEl.querySelector('.replay-clock');
		const trackEl = barEl.querySelector('.replay-track');
		const pausesEl = trackEl.querySelector('.replay-pauses');
		const loadedEl = trackEl.querySelector('.replay-loaded');
		const headEl = trackEl.querySelector('.replay-head');
		const marksEl = barEl.querySelector('.replay-marks');
		const barLiveEl = barEl.querySelector('.replay-bar-live');
		const topbarEl = document.querySelector('.topbar-replay');
		const topbarClockEl = topbarEl.querySelector('.num');
		const commandsEl = document.querySelector('.replay-commands');

		let session = null;
		/** Grows with every start and exit; an answer of an earlier replay is dropped. */
		let generation = 0;
		/** The operation's commands as neutral marks, while "Komut işaretlerini göster" is on. */
		let commandMarkers = [];
		let lastFrameAt = null;
		let lastFullAt = 0;
		let frameRequest = null;
		let pumpTimer = null;
		let summaryLoading = false;
		/** Playing before the time bar was grabbed, or null while it is not held. */
		let heldPlaying = null;

		const url = (path = '') => `/api/operations/${session.summary().operationId}/replay${path}`;

		// --- Start and end ---

		/** Opens the operation's replay, paused at its start; rejects with the reason when there is none. */
		async function start(operationId) {
			const mine = ++generation;
			const summary = await getJson(`/api/operations/${operationId}/replay`);
			if (mine !== generation) {
				return;
			}
			session = Logic.createSession(summary);
			commandMarkers = [];
			summaryLoading = false;
			heldPlaying = null;
			lastFrameAt = null;
			document.body.classList.add('replay');
			[stripEl, barEl, topbarEl].forEach((element) => {
				element.hidden = false;
			});
			hooks.onEnter(session);
			renderSummary();
			loadCommands();
			moved();
			clearInterval(pumpTimer);
			pumpTimer = setInterval(pump, PUMP_MS);
			pump();
			cancelAnimationFrame(frameRequest);
			frameRequest = requestAnimationFrame(frame);
		}

		function exit() {
			if (!session) {
				return;
			}
			generation++;
			session = null;
			clearInterval(pumpTimer);
			cancelAnimationFrame(frameRequest);
			document.body.classList.remove('replay');
			[stripEl, barEl, topbarEl].forEach((element) => {
				element.hidden = true;
			});
			hooks.onExit();
		}

		// --- Playing ---

		function frame(now) {
			frameRequest = requestAnimationFrame(frame);
			const elapsed = lastFrameAt === null ? 0 : now - lastFrameAt;
			lastFrameAt = now;
			if (session.tick(elapsed)) {
				const full = now - lastFullAt >= FULL_FRAME_MS || !session.isPlaying();
				if (full) {
					lastFullAt = now;
				}
				renderHead();
				hooks.onFrame(session, full);
				if (!session.isPlaying()) {
					renderControls();
				}
			}
		}

		/** The playhead was put somewhere, or play, pause or speed changed: everything at once. */
		function moved() {
			renderControls();
			renderHead();
			renderNote();
			hooks.onFrame(session, true);
		}

		/** Runs the change of the session and shows the result. */
		function act(change) {
			change(session);
			moved();
			pump();
		}

		// --- Loading ---

		/** Sends the requests the session wants now, and reads a running operation's summary again when it is due. */
		function pump() {
			const mine = generation;
			session.wanted(Date.now()).forEach((request) => {
				session.begin(request);
				const query = new URLSearchParams({ from: new Date(request.from).toISOString(),
					to: new Date(request.to).toISOString(), hz: String(request.hz) });
				getJson(url(`/track?${query}`)).then((track) => {
					if (mine === generation) {
						session.addTrack(request, track);
						loaded();
					}
				}, (error) => {
					if (mine === generation) {
						session.fail(request, error.message, Date.now());
						renderNote();
					}
				});
			});
			if (!summaryLoading && session.summaryDue(Date.now())) {
				summaryLoading = true;
				getJson(url()).catch(() => null).then((summary) => {
					if (mine === generation) {
						summaryLoading = false;
						session.update(summary, Date.now());
						renderSummary();
						loaded();
					}
				});
			}
			renderNote();
		}

		function loaded() {
			renderLoaded();
			renderHead();
			renderNote();
			hooks.onData(session);
			hooks.onFrame(session, true);
			pump();
		}

		function loadCommands() {
			if (!session || !commandsEl.checked) {
				commandMarkers = [];
				renderMarks();
				return;
			}
			const mine = generation;
			getJson(`/api/operations/${session.summary().operationId}/events?limit=${EVENT_LIMIT}`).then((events) => {
				if (mine === generation && commandsEl.checked) {
					commandMarkers = events.filter((event) => event.type === 'COMMAND').map((event) => ({
						at: Date.parse(event.at), type: 'COMMAND', severity: null, droneId: event.droneId, peerDroneId: null,
						alarmId: null, alarmType: null, summary: event.summary.replace(/^IHA-\d+: /, ''),
					}));
					renderMarks();
				}
			}).catch((error) => console.error('Komut işaretleri alınamadı:', error));
		}

		// --- Rendering ---

		function fraction(ms) {
			const { from, to } = session.summary();
			return to <= from ? 0 : Math.max(0, Math.min(1, (ms - from) / (to - from)));
		}

		const percent = (value) => `${(value * 100).toFixed(3)}%`;

		function spans(container, ranges, className) {
			container.replaceChildren(...ranges.map(({ from, to }) => {
				const span = document.createElement('span');
				span.className = className;
				span.style.left = percent(fraction(from));
				span.style.width = percent(fraction(to) - fraction(from));
				return span;
			}));
		}

		/** What changes only with the summary: the names, the bar's scale, the pauses and marks. */
		function renderSummary() {
			const { name, from, ongoing } = session.summary();
			nameEl.textContent = `Tekrar: ${name} · ${dateText(from)}`;
			nameEl.title = name;
			barLiveEl.hidden = !ongoing;
			spans(pausesEl, session.summary().pauses, 'replay-pause');
			renderLoaded();
			renderMarks();
			renderHead();
		}

		function renderLoaded() {
			spans(loadedEl, session.loadedRanges(), 'replay-loaded-part');
		}

		function renderMarks() {
			if (!session) {
				return;
			}
			const { markers, from, to } = session.summary();
			const focused = [...marksEl.children].indexOf(document.activeElement);
			marksEl.replaceChildren(...Logic.timelineMarks([...markers,
				...commandMarkers.filter((marker) => marker.at >= from && marker.at <= to)], from, to, marksEl.clientWidth)
				.map((mark) => {
					const button = document.createElement('button');
					button.type = 'button';
					button.className = `replay-mark ${mark.kind}`;
					button.style.left = percent(mark.x);
					button.title = Logic.markText(mark, timeText, hooks.droneLabel, hooks.alarmTypeLabel);
					button.setAttribute('aria-label', `${button.title}: 5 sn öncesine git`);
					button.addEventListener('click', () => {
						act((s) => s.seekToMarker(mark.main));
						hooks.onMarker(session, Logic.markDrones(mark.main));
					});
					return button;
				}));
			marksEl.children[focused]?.focus({ preventScroll: true });
		}

		function clockText() {
			return `${timeText(session.time())} · ${formatElapsed(session.elapsed())}`;
		}

		function renderHead() {
			const text = clockText();
			headEl.style.left = percent(fraction(session.time()));
			if (clockEl.textContent !== text) {
				clockEl.textContent = text;
				topbarClockEl.textContent = text;
				trackEl.setAttribute('aria-valuenow', String(Math.round(session.elapsed() / 1000)));
				trackEl.setAttribute('aria-valuemax',
					String(Math.round((session.summary().to - session.summary().from) / 1000)));
				trackEl.setAttribute('aria-valuetext', text);
			}
		}

		function renderControls() {
			const playing = session.isPlaying();
			playEl.querySelector('use').setAttribute('href', playing ? '#i-pause-bars' : '#i-play');
			playEl.querySelector('span').textContent = playing ? 'DURAKLAT' : 'OYNAT';
			playEl.title = playing ? 'Duraklat (P)' : 'Oynat (P)';
			speedButtons.forEach((button) => {
				button.setAttribute('aria-checked', String(Number(button.dataset.speed) === session.speed()));
			});
		}

		/** Beside the operation's name: that this is not live, or why the replay does not go on. */
		function renderNote() {
			const error = session.error();
			// The zones of that day are not recorded (until V15), so those on the map must not pass for them.
			const text = error ? `Kayıt alınamadı: ${error} · yeniden deneniyor`
				: `canlı veri değil · ${session.isLoading() ? 'kayıt yükleniyor…' : 'yasak bölgeler bugünkü hâliyle'}`;
			if (noteEl.textContent !== text) {
				noteEl.textContent = text;
			}
			noteEl.classList.toggle('crit-text', error !== null);
		}

		// --- Controls ---

		playEl.addEventListener('click', () => act((s) => s.toggle()));
		barEl.querySelectorAll('[data-seek]').forEach((button) => {
			button.addEventListener('click', () => act((s) => s.seekBy(Number(button.dataset.seek))));
		});
		speedButtons.forEach((button) => {
			button.addEventListener('click', () => act((s) => s.setSpeed(Number(button.dataset.speed))));
		});
		// A clicked button keeps no focus, else Space would press it again instead of acknowledging an alarm (K8).
		barEl.addEventListener('click', (event) => {
			if (event.detail > 0) {
				document.activeElement?.closest?.('.replay-bar button')?.blur();
			}
		});
		[stripEl.querySelector('.replay-exit'), barLiveEl].forEach((button) => button.addEventListener('click', exit));
		commandsEl.addEventListener('change', loadCommands);
		new ResizeObserver(renderMarks).observe(marksEl);

		function seekTo(event) {
			const box = trackEl.getBoundingClientRect();
			const { from, to } = session.summary();
			act((s) => s.seek(from + (event.clientX - box.left) / box.width * (to - from)));
		}
		trackEl.addEventListener('pointerdown', (event) => {
			if (event.button !== 0) {
				return;
			}
			trackEl.setPointerCapture(event.pointerId);
			heldPlaying = session.isPlaying();
			session.pause();
			seekTo(event);
		});
		trackEl.addEventListener('pointermove', (event) => {
			if (heldPlaying !== null && session) {
				seekTo(event);
			}
		});
		['pointerup', 'pointercancel'].forEach((type) => trackEl.addEventListener(type, () => {
			const resume = heldPlaying;
			heldPlaying = null;
			// Let go at the very end, play() would start over.
			if (resume && session && !session.isAtEnd()) {
				act((s) => s.play());
			}
		}));

		// Before the map's own handler: Leaflet pans a focused map with the arrow keys.
		document.addEventListener('keydown', (event) => {
			const wanted = session && !Layout.isTyping(event) ? Logic.keyAction(event) : null;
			if (!wanted) {
				return;
			}
			event.preventDefault();
			event.stopPropagation();
			if (wanted.action === 'toggle') {
				if (!event.repeat) {
					act((s) => s.toggle());
				}
			} else if (wanted.action === 'seek') {
				act((s) => s.seekBy(wanted.ms));
			} else {
				act((s) => s.stepSpeed(wanted.step));
			}
		}, true);

		return {
			start,
			exit,
			isOpen: () => session !== null,
			session: () => session,
			/** The operation being replayed, or null. */
			operationId: () => session?.summary().operationId ?? null,
			/** Why no command can be given now, or null. */
			commandBlock: () => (session ? COMMAND_BLOCK : null),
		};
	}

	return { attach, COMMAND_BLOCK };
})();
