'use strict';

/*
 * The flight replay without a map or a page (docs/design/3d-gorunum.md, section 3): its clock, which parts of the
 * recorded tracks to load, the drones' interpolated states at the playhead, and the marks of the timeline. No DOM,
 * no Leaflet, no requests, so the 2D map and the 3D view can share it and it is tested on its own
 * (src/test/resources/js/replay-logic.test.js, run by ReplayLogicJsTest). Exposed as window.OtonomReplayLogic
 * (globalThis.OtonomReplayLogic outside a browser).
 *
 * createSession(summary) takes the answer of GET /api/operations/{id}/replay (ReplayDto). Its user
 * - calls tick(elapsedMs) as real time passes and reads snapshot(),
 * - requests what wanted(nowMs) lists (GET .../replay/track), telling begin(), then addTrack() or fail(),
 * - for a running operation, reads the summary again when summaryDue(nowMs) and gives it to update().
 *
 * Two layers of parts are loaded: a coarse overview of the whole operation (trail, scrubbing) and 2 Hz parts of five
 * minutes around the playhead. Playing waits for the 2 Hz part it is in. All times are epoch milliseconds.
 *
 * A gap in the data longer than GAP_MS is never interpolated: the drone stays where it was last seen and turns STALE
 * and LOST by the replay's own time, with the thresholds of the live state.
 */
(function (root) {
	const SPEEDS = [1, 4, 10];
	const DETAIL_HZ = 2;
	const DETAIL_PART_MS = 5 * 60 * 1000;
	const OVERVIEW_PART_MS = 60 * 60 * 1000;
	/** Up to this long an operation's overview is at 1 Hz, a longer one's at 0.2 Hz. */
	const OVERVIEW_FINE_MAX_MS = 2 * 60 * 60 * 1000;
	/** At most this many 2 Hz parts are kept. */
	const MAX_DETAIL_PARTS = 8;
	/** 2 Hz parts loaded ahead of the playhead per speed; one part lasts 30 s at x10. */
	const PARTS_AHEAD = { 1: 2, 4: 3, 10: 4 };
	const MAX_REQUESTS = 2;
	const RETRY_MS = 5000;
	/** Longer than this without a sample is a gap: no interpolation. Also where a drone turns STALE. */
	const GAP_MS = 3000;
	const LOST_MS = 10000;
	/** Clicking an alarm mark goes this long before it (decision K5). */
	const MARK_LEAD_MS = 5000;
	const SEEK_MS = 10000;
	const SEEK_LONG_MS = 60000;
	/** One tick never counts as more real time than this: a page that was in the background does not leap ahead. */
	const MAX_TICK_MS = 1000;
	/** A running operation's summary is read this often near its end, and further from it. */
	const NEAR_END_MS = 30000;
	const SUMMARY_NEAR_MS = 5000;
	const SUMMARY_FAR_MS = 30000;
	const OVERVIEW_GROW_MS = 60000;
	/** Every part starts on a bucket of every rate (0.2 Hz: 5 s). */
	const PART_STEP_MS = 5000;
	const EARTH_RADIUS_M = 6371000;
	const COLLISION_TYPE = 'COLLISION_RISK';

	const clamp = (value, min, max) => Math.max(min, Math.min(max, value));

	// --- Interpolation -------------------------------------------------------------------------

	/** Between two values; the first alone when the second is unknown, null when the first is. */
	function lerp(a, b, f) {
		if (a == null) {
			return null;
		}
		return b == null ? a : a + (b - a) * f;
	}

	/** Between two headings in degrees, the short way round (359 -> 1 passes 0); within [0, 360). */
	function lerpAngle(a, b, f) {
		if (a == null || b == null) {
			return a ?? null;
		}
		const turn = ((b - a) % 360 + 540) % 360 - 180;
		return ((a + turn * f) % 360 + 360) % 360;
	}

	/** The index of the last time <= t, or -1. */
	function lastAtOrBefore(times, t) {
		let low = 0;
		let high = times.length;
		while (low < high) {
			const middle = (low + high) >> 1;
			if (times[middle] <= t) {
				low = middle + 1;
			} else {
				high = middle;
			}
		}
		return low - 1;
	}

	/** The live state's rule (ONLINE under 3 s, STALE to 10 s, then LOST), on the replay's time. */
	function linkStatus(ageMs) {
		return ageMs < GAP_MS ? 'ONLINE' : (ageMs <= LOST_MS ? 'STALE' : 'LOST');
	}

	function distanceM(a, b) {
		const rad = Math.PI / 180;
		const x = (b.lon - a.lon) * rad * Math.cos((a.lat + b.lat) / 2 * rad);
		const y = (b.lat - a.lat) * rad;
		return Math.hypot(x, y) * EARTH_RADIUS_M;
	}

	// --- Parts of the tracks ----------------------------------------------------------------------

	/** The fastest allowed rate not above the wanted one, else the slowest. */
	function pickHz(allowed, wanted) {
		const slower = allowed.filter((hz) => hz <= wanted);
		return slower.length > 0 ? Math.max(...slower) : Math.min(...allowed);
	}

	/** The length of a part: partMs, or less when that many drones would pass the samples one answer may hold. */
	function partLength(partMs, hz, droneCount, maxSamples) {
		const budget = Math.floor(maxSamples / (hz * Math.max(1, droneCount))) * 1000;
		return Math.max(PART_STEP_MS, Math.min(partMs, Math.floor(budget / PART_STEP_MS) * PART_STEP_MS));
	}

	/** The 2 Hz parts to have at the playhead's part, most urgent first: it, those ahead, the one behind. */
	function detailPlan(index, speed, lastIndex) {
		const plan = [index];
		for (let i = 1; i <= (PARTS_AHEAD[speed] ?? 2); i++) {
			plan.push(index + i);
		}
		plan.push(index - 1);
		return plan.filter((i) => i >= 0 && i <= lastIndex);
	}

	// --- Timeline marks ----------------------------------------------------------------------------

	const ALARM_MARKS = ['ALARM_RAISED', 'ALARM_ESCALATED', 'ALARM'];
	const STATUS_MARKS = ['STARTED', 'PAUSED', 'RESUMED', 'COMPLETED', 'ABORTED'];

	function markKind(marker) {
		if (ALARM_MARKS.includes(marker.type)) {
			return marker.severity === 'CRITICAL' ? 'crit' : 'warn';
		}
		return STATUS_MARKS.includes(marker.type) || marker.type === 'COMMAND' ? 'neutral' : null;
	}

	/**
	 * The marks of a timeline widthPx wide: { x (0..1), kind: 'crit' | 'warn' | 'neutral', main, items }. Alarms raised
	 * or escalated in their severity's color, status changes and commands neutral; acknowledged and cleared ones have
	 * none (they are in the event log). Marks closer than minGapPx become one, showing the highest severity: main is the
	 * first marker of it.
	 */
	function timelineMarks(markers, from, to, widthPx, minGapPx = 10) {
		const rank = { neutral: 0, warn: 1, crit: 2 };
		const length = Math.max(1, to - from);
		const marks = [];
		[...markers].filter((marker) => markKind(marker) !== null).sort((a, b) => a.at - b.at).forEach((marker) => {
			const x = clamp((marker.at - from) / length, 0, 1);
			const kind = markKind(marker);
			const last = marks.at(-1);
			if (last && (x - last.x) * widthPx < minGapPx) {
				last.items.push(marker);
				if (rank[kind] > rank[last.kind]) {
					last.kind = kind;
					last.main = marker;
				}
			} else {
				marks.push({ x, kind, main: marker, items: [marker] });
			}
		});
		return marks;
	}

	/** "21:14:32 · IHA-3 · Yasak bölge ihlali", with " +2" when more marks are under it. */
	function markText(mark, timeText, droneLabel, alarmTypeLabel) {
		const { main } = mark;
		let what = main.summary ?? '';
		if (main.alarmType != null && main.droneId != null) {
			const who = main.peerDroneId == null ? droneLabel(main.droneId)
				: `${droneLabel(main.droneId)} ↔ ${droneLabel(main.peerDroneId)}`;
			what = `${who} · ${alarmTypeLabel(main.alarmType)}`
				+ (main.type === 'ALARM_ESCALATED' ? ' (kritiğe yükseldi)' : '');
		} else if (main.type === 'COMMAND' && main.droneId != null) {
			what = `${droneLabel(main.droneId)} · ${what}`;
		}
		const more = mark.items.length - 1;
		return `${timeText(main.at)} · ${what}${more > 0 ? ` +${more}` : ''}`;
	}

	/** The drones of a marker, the lower number first (the one selected, as with a live pair alarm). */
	function markDrones(marker) {
		return [marker.droneId, marker.peerDroneId].filter((id) => id != null).sort((a, b) => a - b);
	}

	/** alarmId -> the alarm as it was at t, from the markers up to then: { id, type, droneId, peerDroneId, severity, ... }. */
	function activeAlarms(markers, t) {
		const active = new Map();
		for (const marker of markers) {
			if (marker.at > t) {
				break;
			}
			if (marker.alarmId == null) {
				continue;
			}
			if (marker.type === 'ALARM_CLEARED') {
				active.delete(marker.alarmId);
			} else if (marker.type === 'ALARM_RAISED' || marker.type === 'ALARM_ESCALATED') {
				active.set(marker.alarmId, {
					id: marker.alarmId, type: marker.alarmType, droneId: marker.droneId, peerDroneId: marker.peerDroneId ?? null,
					severity: marker.type === 'ALARM_ESCALATED' ? 'CRITICAL' : marker.severity ?? 'WARNING',
					active: true, acknowledged: false,
				});
			} else if (marker.type === 'ALARM_ACKNOWLEDGED' && active.has(marker.alarmId)) {
				active.get(marker.alarmId).acknowledged = true;
			}
		}
		return active;
	}

	// --- Routes ----------------------------------------------------------------------------------

	/**
	 * The legs of a planned route for DESIGN.md 6: [{ from, to, kind }] with waypoint indexes and kind 'done', 'active'
	 * or 'next'. Mission item k is waypoint k (1-based), so a drone flying to item k is on the leg k-1 -> k. Every leg
	 * is 'next' while the item is unknown (rows from before V14) or the drone flies to the first waypoint; all are
	 * 'done' once an open route's items are behind.
	 */
	function routeLegs(route, missionSeq) {
		const n = route.waypoints.length;
		const legCount = n < 2 ? 0 : (route.loop ? n : n - 1);
		let active = -1;
		if (missionSeq != null && missionSeq > n) {
			active = n - 1;   // a loop's closing leg; past the last leg of an open route
		} else if (missionSeq != null && missionSeq >= 2) {
			active = missionSeq - 2;
		}
		return Array.from({ length: legCount }, (_, i) => ({
			from: i,
			to: (i + 1) % n,
			kind: i === active ? 'active' : (i < active ? 'done' : 'next'),
		}));
	}

	// --- Keys --------------------------------------------------------------------------------------

	/**
	 * What a key does while a replay is open: { action: 'toggle' }, { action: 'seek', ms } or { action: 'speed', step };
	 * null for every other key. Space is never one: it acknowledges the live critical alarm. On a Turkish keyboard [ and ]
	 * are AltGr + 8 / 9, which Windows reports with ctrlKey and altKey set.
	 */
	function keyAction({ key, shiftKey = false, ctrlKey = false, altKey = false, metaKey = false }) {
		if ((key === '[' || key === ']') && ctrlKey === altKey && !metaKey) {
			return { action: 'speed', step: key === '[' ? -1 : 1 };
		}
		if (ctrlKey || altKey || metaKey) {
			return null;
		}
		if (key === 'p' || key === 'P') {
			return { action: 'toggle' };
		}
		if (key === 'ArrowLeft' || key === 'ArrowRight') {
			return { action: 'seek', ms: (key === 'ArrowLeft' ? -1 : 1) * (shiftKey ? SEEK_LONG_MS : SEEK_MS) };
		}
		return null;
	}

	// --- Session ------------------------------------------------------------------------------------

	/** ReplayDto with its instants as epoch ms. */
	function parseSummary(dto) {
		const at = (text) => Date.parse(text);
		const end = (text) => (text == null ? Infinity : at(text));
		const interval = (i) => ({ ...i, from: at(i.from), to: at(i.to) });
		return {
			operationId: dto.operationId,
			name: dto.name,
			status: dto.status,
			from: at(dto.from),
			to: at(dto.to),
			ongoing: dto.ongoing,
			allowedHz: dto.allowedHz,
			maxSamples: dto.maxSamples,
			drones: dto.drones.map((drone) => ({ droneId: drone.droneId, intervals: drone.intervals.map(interval) })),
			pauses: dto.pauses.map(interval),
			markers: dto.markers.map((marker) => ({ ...marker, at: at(marker.at) })).sort((a, b) => a.at - b.at),
			routes: dto.routes.map(interval),
			homes: dto.homes.map((home) => ({ ...home, at: at(home.at) })).sort((a, b) => a.at - b.at),
			// Missing in the answer of an older core.
			zones: (dto.zones ?? []).map((zone) => ({ ...zone, createdAt: zone.createdAt == null ? -Infinity : at(zone.createdAt),
				deletedAt: end(zone.deletedAt), validFrom: zone.validFrom == null ? -Infinity : at(zone.validFrom),
				validUntil: end(zone.validUntil) })),
		};
	}

	function createSession(summaryDto) {
		let summary = parseSummary(summaryDto);
		let t = summary.from;
		let playing = false;
		let speed = SPEEDS[0];
		let summaryAt = null;

		// --- Layers of parts ---

		function layer(name, wantedHz, partMs) {
			const hz = pickHz(summary.allowedHz, wantedHz);
			return {
				name,
				hz,
				partMs: partLength(partMs, hz, summary.drones.length, summary.maxSamples),
				/** index -> { loadedTo, drones: Map(droneId -> columns, ts being epoch ms), modes } */
				parts: new Map(),
				/** index -> { retryAt, message } of the last failed request */
				failed: new Map(),
				loading: new Set(),
			};
		}

		const overview = layer('overview', summary.to - summary.from <= OVERVIEW_FINE_MAX_MS ? 1 : 0.2, OVERVIEW_PART_MS);
		const detail = layer('detail', DETAIL_HZ, DETAIL_PART_MS);

		const indexAt = (l, time) => Math.max(0, Math.floor((time - summary.from) / l.partMs));
		const lastIndex = (l) => (summary.to <= summary.from ? -1 : indexAt(l, summary.to - 1));
		const partEnd = (l, index) => Math.min(summary.from + (index + 1) * l.partMs, summary.to);

		/**
		 * Nothing to load for the part. The last part of a running operation grows: its 2 Hz one is read again whenever
		 * the end moved, its long overview one only every OVERVIEW_GROW_MS (path() takes the 2 Hz samples meanwhile).
		 */
		function isComplete(l, index) {
			const missing = partEnd(l, index) - (l.parts.get(index)?.loadedTo ?? -Infinity);
			return missing <= 0 || (l === overview && summary.ongoing && missing < OVERVIEW_GROW_MS);
		}

		/** The 2 Hz samples at this time are there (or there can be none). */
		function isReady(time) {
			const index = Math.min(indexAt(detail, time), lastIndex(detail));
			return index < 0 || (detail.parts.get(index)?.loadedTo ?? -Infinity) >= Math.min(time, summary.to);
		}

		/** The requests to send now, most urgent first: { layer, index, from, to, hz }. */
		function wanted(nowMs) {
			const running = overview.loading.size + detail.loading.size;
			const plan = detailPlan(Math.min(indexAt(detail, t), Math.max(0, lastIndex(detail))), speed, lastIndex(detail));
			const all = [
				...plan.slice(0, 1).map((index) => [detail, index]),
				...Array.from({ length: lastIndex(overview) + 1 }, (_, index) => [overview, index]),
				...plan.slice(1).map((index) => [detail, index]),
			];
			return all
				.filter(([l, index]) => !isComplete(l, index) && !l.loading.has(index)
					&& !(l.failed.get(index)?.retryAt > nowMs))
				.slice(0, Math.max(0, MAX_REQUESTS - running))
				.map(([l, index]) => ({ layer: l.name, index, from: summary.from + index * l.partMs, to: partEnd(l, index),
					hz: l.hz }));
		}

		const layerOf = (request) => (request.layer === 'detail' ? detail : overview);

		function begin(request) {
			layerOf(request).loading.add(request.index);
		}

		/** @param track the ReplayTrackDto that answered the request */
		function addTrack(request, track) {
			const l = layerOf(request);
			l.loading.delete(request.index);
			l.failed.delete(request.index);
			const start = Date.parse(track.from);
			l.parts.set(request.index, {
				loadedTo: request.to,
				modes: track.modes,
				drones: new Map(track.drones.map((columns) => [columns.droneId,
					{ ...columns, ts: columns.t.map((offset) => start + offset) }])),
			});
			if (l === detail) {
				dropFarParts();
			}
		}

		function fail(request, message, nowMs) {
			const l = layerOf(request);
			l.loading.delete(request.index);
			l.failed.set(request.index, { retryAt: nowMs + RETRY_MS, message });
		}

		function dropFarParts() {
			const here = indexAt(detail, t);
			const farthest = [...detail.parts.keys()].sort((a, b) => Math.abs(b - here) - Math.abs(a - here));
			while (detail.parts.size > MAX_DETAIL_PARTS) {
				detail.parts.delete(farthest.shift());
			}
		}

		// --- Clock ---

		function seek(time) {
			t = clamp(time, summary.from, summary.to);
		}

		/** Real time passed; true when the playhead moved. It waits for the 2 Hz part it is in. */
		function tick(elapsedMs) {
			if (!playing || !isReady(t)) {
				return false;
			}
			const before = t;
			seek(t + clamp(elapsedMs, 0, MAX_TICK_MS) * speed);
			// At the end of a running operation it goes on as new data comes; an ended one stops.
			if (t >= summary.to && !summary.ongoing) {
				playing = false;
				return true;
			}
			return t !== before;
		}

		function play() {
			if (t >= summary.to && !summary.ongoing) {
				t = summary.from;
			}
			playing = true;
		}

		function pause() {
			playing = false;
		}

		function setSpeed(value) {
			if (SPEEDS.includes(value)) {
				speed = value;
			}
		}

		// --- Summary of a running operation ---

		function summaryDue(nowMs) {
			if (!summary.ongoing) {
				return false;
			}
			summaryAt ??= nowMs;
			return nowMs - summaryAt >= (summary.to - t < NEAR_END_MS ? SUMMARY_NEAR_MS : SUMMARY_FAR_MS);
		}

		/** A newer summary of the same operation, or null when reading it failed (the next one is tried later). */
		function update(dto, nowMs) {
			summaryAt = nowMs;
			if (dto && dto.operationId === summary.operationId) {
				const next = parseSummary(dto);
				// Never backwards: the window only grows while the operation runs.
				summary = { ...next, to: next.ongoing ? Math.max(next.to, summary.to) : next.to };
				seek(t);
			}
		}

		// --- States at the playhead ---

		/** The samples around time: { prev, next } as { part, columns, i, at }, from both layers. */
		function around(droneId, time) {
			let prev = null;
			let next = null;
			const look = (l, index) => {
				const part = l.parts.get(index);
				const columns = part?.drones.get(droneId);
				if (!columns) {
					return;
				}
				const i = lastAtOrBefore(columns.ts, time);
				if (i >= 0 && (prev === null || columns.ts[i] > prev.at)) {
					prev = { part, columns, i, at: columns.ts[i] };
				}
				if (i + 1 < columns.ts.length && (next === null || columns.ts[i + 1] < next.at)) {
					next = { part, columns, i: i + 1, at: columns.ts[i + 1] };
				}
			};
			const d = indexAt(detail, time);
			[d - 1, d, d + 1].forEach((index) => look(detail, index));
			for (let index = indexAt(overview, time) + 1; index >= 0; index--) {
				look(overview, index);
				if (prev !== null && index <= indexAt(overview, time)) {
					break;
				}
			}
			return { prev, next };
		}

		/**
		 * The drone at time in the shape of its live state (DroneStateResponseDto, the fields the record has), or null
		 * while it was not in the operation. Before its first sample its position is null and ageMs too.
		 */
		function stateAt(droneId, time) {
			const drone = summary.drones.find((d) => d.droneId === droneId);
			const interval = drone?.intervals.find((i) => i.from <= time && time <= i.to);
			if (!interval) {
				return null;
			}
			let { prev, next } = around(droneId, time);
			if (prev === null || prev.at < interval.from) {
				return { droneId, replay: true, linkStatus: 'LOST', ageMs: null, position: null };
			}
			// Until the 2 Hz part is there the overview's samples may be further apart than a gap.
			const longest = isReady(time) ? GAP_MS : Math.max(GAP_MS, 1500 / overview.hz);
			if (next !== null && (next.at > interval.to || next.at - prev.at > longest)) {
				next = null;
			}
			const f = next === null ? 0 : (time - prev.at) / (next.at - prev.at);
			const value = (name) => prev.columns[name]?.[prev.i] ?? null;
			const nextValue = (name) => (next === null ? null : next.columns[name]?.[next.i] ?? null);
			const between = (name) => lerp(value(name), nextValue(name), f);
			const vd = between('vd');
			const ageMs = next === null ? time - prev.at : 0;
			return {
				droneId,
				replay: true,
				linkStatus: linkStatus(ageMs),
				ageMs,
				position: { lat: between('lat'), lon: between('lon'), altMsl: between('altMsl'), altRel: between('altRel'),
					heading: lerpAngle(value('heading'), nextValue('heading'), f) },
				velocity: { groundSpeed: between('groundSpeed'), vn: between('vn'), ve: between('ve'), vd,
					climbRate: vd == null ? null : -vd },
				attitude: { roll: between('roll'), pitch: between('pitch') },
				status: { mode: prev.part.modes[value('mode')] ?? null, armed: value('armed'), missionSeq: value('missionSeq') },
				battery: { percent: value('battery') },
			};
		}

		/**
		 * The pairs with an active collision alarm, as the conflicts the maps draw (ConflictDto): their distances come
		 * from the recorded positions. No prediction is recorded, so there is no closest approach.
		 */
		function pairs(states, alarms) {
			const result = [];
			alarms.forEach((alarm) => {
				const a = states.get(alarm.droneId);
				const b = states.get(alarm.peerDroneId);
				if (alarm.type !== COLLISION_TYPE || a?.position?.lat == null || b?.position?.lat == null) {
					return;
				}
				const altitude = a.position.altMsl != null && b.position.altMsl != null ? 'altMsl' : 'altRel';
				const ageMs = Math.max(a.ageMs, b.ageMs);
				result.push({
					alarmId: alarm.id, droneId: alarm.droneId, peerDroneId: alarm.peerDroneId, severity: alarm.severity,
					horizontalM: distanceM(a.position, b.position),
					verticalM: Math.abs((a.position[altitude] ?? 0) - (b.position[altitude] ?? 0)),
					tCpaS: null, cpa1: null, cpa2: null,
					stale: linkStatus(ageMs) !== 'ONLINE',
					computedAt: new Date(t - ageMs).toISOString(),
				});
			});
			return result;
		}

		function snapshot() {
			const states = new Map(summary.drones.map(({ droneId }) => [droneId, stateAt(droneId, t)]));
			const alarms = activeAlarms(summary.markers, t);
			return { t, states, alarms, conflicts: pairs(states, alarms) };
		}

		// --- Paths, routes, homes ---

		/**
		 * The drone's recorded way between two times as pieces of [lat, lon, altRel], cut where the data has a gap: from the
		 * overview, and from the 2 Hz parts after its end.
		 */
		function path(droneId, fromMs, toMs) {
			const longest = Math.max(GAP_MS, 1500 / overview.hz);
			const pieces = [];
			let lastAt = -Infinity;
			const inOrder = (l) => [...l.parts.keys()].sort((a, b) => a - b).map((index) => l.parts.get(index));
			for (const part of [...inOrder(overview), ...inOrder(detail)]) {
				const columns = part.drones.get(droneId);
				if (!columns) {
					continue;
				}
				for (let i = Math.max(0, lastAtOrBefore(columns.ts, fromMs)); i < columns.ts.length; i++) {
					const at = columns.ts[i];
					if (at > toMs) {
						break;
					}
					if (at < fromMs || at <= lastAt || columns.lat[i] == null || columns.lon[i] == null) {
						continue;
					}
					if (at - lastAt > longest) {
						pieces.push([]);
					}
					pieces.at(-1).push([columns.lat[i], columns.lon[i], columns.altRel?.[i] ?? null]);
					lastAt = at;
				}
			}
			return pieces;
		}

		/** The flown trail behind the playhead, durationMs long (Infinity: from the start), up to the drone itself. */
		function trail(droneId, durationMs) {
			const pieces = path(droneId, Math.max(summary.from, t - durationMs), t);
			const state = stateAt(droneId, t);
			if (pieces.length > 0 && state?.linkStatus === 'ONLINE' && state.position?.lat != null) {
				pieces.at(-1).push([state.position.lat, state.position.lon, state.position.altRel]);
			}
			return pieces;
		}

		const routeAt = (droneId) => summary.routes.findLast((r) => r.droneId === droneId && r.from <= t && t <= r.to) ?? null;

		const homeAt = (droneId) => summary.homes.findLast((h) => h.droneId === droneId && h.at <= t)
			?? summary.homes.find((h) => h.droneId === droneId) ?? null;

		/** The first loaded position of the drone, { lat, lon }, or null: where it is taken to have started without a home. */
		function startOf(droneId) {
			const [first] = path(droneId, summary.from, t)[0] ?? [];
			return first ? { lat: first[0], lon: first[1] } : null;
		}

		/**
		 * The no-fly zones of the playhead's moment (decision K2): drawn by then, not deleted yet and within their validity.
		 * One that is switched off is among them (active: false); when that was done is not recorded.
		 */
		const zonesAt = () => summary.zones.filter((zone) => zone.createdAt <= t && t < zone.deletedAt
			&& zone.validFrom <= t && t < zone.validUntil);

		/** The loaded 2 Hz parts, joined, for the timeline: [{ from, to }]. */
		function loadedRanges() {
			const ranges = [];
			[...detail.parts.keys()].sort((a, b) => a - b).forEach((index) => {
				const from = summary.from + index * detail.partMs;
				const to = detail.parts.get(index).loadedTo;
				if (ranges.at(-1)?.to === from) {
					ranges.at(-1).to = to;
				} else {
					ranges.push({ from, to });
				}
			});
			return ranges;
		}

		return {
			summary: () => summary,
			time: () => t,
			elapsed: () => t - summary.from,
			isPlaying: () => playing,
			/** At the end of an operation that is over. */
			isAtEnd: () => t >= summary.to && !summary.ongoing,
			speed: () => speed,
			play,
			pause,
			toggle: () => (playing ? pause() : play()),
			seek,
			seekBy: (ms) => seek(t + ms),
			/** An alarm or status mark: MARK_LEAD_MS before it, paused (K5). */
			seekToMarker: (marker) => {
				pause();
				seek(marker.at - MARK_LEAD_MS);
			},
			setSpeed,
			stepSpeed: (step) => setSpeed(SPEEDS[clamp(SPEEDS.indexOf(speed) + step, 0, SPEEDS.length - 1)]),
			tick,
			/** The playhead's 2 Hz part is not there yet. */
			isLoading: () => !isReady(t),
			/** The whole operation's coarse tracks are there. */
			isOverviewLoaded: () => {
				const last = lastIndex(overview);
				return last >= 0 && Array.from({ length: last + 1 }, (_, i) => i).every((i) => isComplete(overview, i));
			},
			/** Why the playhead's 2 Hz part or a part of the overview could not be read (it is tried again), or null. */
			error: () => (detail.failed.get(Math.min(indexAt(detail, t), lastIndex(detail)))
				?? [...overview.failed.values()].at(-1))?.message ?? null,
			wanted,
			begin,
			addTrack,
			fail,
			summaryDue,
			update,
			stateAt,
			snapshot,
			path,
			trail,
			routeAt,
			homeAt,
			startOf,
			zonesAt,
			loadedRanges,
		};
	}

	root.OtonomReplayLogic = {
		SPEEDS,
		MARK_LEAD_MS,
		lerpAngle,
		linkStatus,
		partLength,
		detailPlan,
		timelineMarks,
		markText,
		markDrones,
		activeAlarms,
		routeLegs,
		keyAction,
		createSession,
	};
})(typeof window !== 'undefined' ? window : globalThis);
