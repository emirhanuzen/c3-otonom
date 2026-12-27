'use strict';

/*
 * Tests of static/js/replay-logic.js, run by ReplayLogicJsTest (GraalJS). Each entry of `tests` is one test; a thrown
 * Error fails it.
 */
const Logic = globalThis.OtonomReplayLogic;

function assertEqual(actual, expected, what) {
	const a = JSON.stringify(actual);
	const e = JSON.stringify(expected);
	if (a !== e) {
		throw new Error(`${what}: expected ${e}, was ${a}`);
	}
}

function assertNear(actual, expected, tolerance, what) {
	if (!(Math.abs(actual - expected) <= tolerance)) {
		throw new Error(`${what}: expected ${expected} ± ${tolerance}, was ${actual}`);
	}
}

const T0 = Date.parse('2026-12-26T18:00:00Z');
const MIN = 60 * 1000;
const iso = (ms) => new Date(ms).toISOString();

/** A ReplayDto of an operation from T0 on, lengthMs long. */
function summary(lengthMs, overrides) {
	const whole = [{ from: iso(T0), to: iso(T0 + lengthMs) }];
	return { operationId: 1, name: 'Şafak', status: 'COMPLETED', from: iso(T0), to: iso(T0 + lengthMs), ongoing: false,
		allowedHz: [0.2, 1, 2, 10], maxSamples: 100000, drones: [{ droneId: 1, intervals: whole }], pauses: [], markers: [],
		routes: [], homes: [], ...overrides };
}

/**
 * A ReplayTrackDto for the request: drone 1 flies north, 0.0001 degrees a second; keep(offset ms from T0) tells which
 * samples exist.
 */
function track(request, { keep = () => true, droneIds = [1], columns = {} } = {}) {
	const step = 1000 / request.hz;
	const t = [];
	for (let at = request.from; at < request.to; at += step) {
		if (keep(at - T0)) {
			t.push(at - request.from);
		}
	}
	const seconds = t.map((offset) => (request.from + offset - T0) / 1000);
	const all = (value) => t.map(() => value);
	return { from: iso(request.from), to: iso(request.to), hz: request.hz, modes: ['AUTO'], drones: droneIds.map((droneId) => ({
		droneId, t, lat: seconds.map((s) => 38 + s * 0.0001), lon: all(39), altMsl: seconds.map((s) => 1000 + s), altRel: all(100),
		heading: all(0), groundSpeed: all(20), vn: all(20), ve: all(0), vd: all(-1), roll: all(null), pitch: all(null),
		mode: all(0), armed: all(true), battery: all(80), missionSeq: all(2), late: all(false), ...columns })) };
}

/** Answers everything the session wants, until it wants nothing. */
function loadAll(session, options, nowMs = 0) {
	const sent = [];
	for (let requests = session.wanted(nowMs); requests.length > 0; requests = session.wanted(nowMs)) {
		requests.forEach((request) => {
			sent.push(request);
			session.begin(request);
			session.addTrack(request, track(request, options));
		});
	}
	return sent;
}

function loaded(lengthMs, overrides, options) {
	const session = Logic.createSession(summary(lengthMs, overrides));
	loadAll(session, options);
	return session;
}

const at = (session) => session.time() - T0;

function marker(offset, type, overrides) {
	return { at: iso(T0 + offset), type, severity: null, droneId: null, peerDroneId: null, alarmId: null, alarmType: null,
		summary: '', ...overrides };
}

const alarm = (offset, type, overrides) => marker(offset, type, { alarmId: 7, droneId: 3, alarmType: 'GEOFENCE_VIOLATION',
	...overrides });

const tests = {

	// --- clock ---------------------------------------------------------------------------------

	'opens paused at the start and moves with the speed'() {
		const session = loaded(10 * MIN);
		assertEqual([at(session), session.isPlaying(), session.speed()], [0, false, 1], 'opened');
		assertEqual([session.tick(500), at(session)], [false, 0], 'paused');
		session.play();
		session.tick(500);
		assertEqual(at(session), 500, 'x1');
		session.setSpeed(4);
		session.tick(500);
		assertEqual(at(session), 2500, 'x4');
		session.setSpeed(10);
		session.tick(500);
		assertEqual(at(session), 7500, 'x10');
	},

	'only x1, x4 and x10, stepped without going round'() {
		const session = loaded(MIN);
		session.setSpeed(3);
		assertEqual(session.speed(), 1, 'x3 is ignored');
		const speeds = [-1, 1, 1, 1, -1].map((step) => {
			session.stepSpeed(step);
			return session.speed();
		});
		assertEqual(speeds, [1, 4, 10, 10, 4], 'steps');
	},

	'at x10 it stops exactly at the end, and play then starts over'() {
		const session = loaded(MIN);
		session.setSpeed(10);
		session.seek(T0 + MIN - 3000);
		session.play();
		assertEqual([session.tick(900), at(session), session.isPlaying(), session.isAtEnd()], [true, MIN, false, true], 'end');
		session.play();
		assertEqual([at(session), session.isPlaying()], [0, true], 'again');
	},

	'seeking stays within the operation and keeps playing or pausing'() {
		const session = loaded(MIN);
		session.seekBy(-10000);
		assertEqual(at(session), 0, 'before the start');
		session.play();
		session.seekBy(25000);
		session.seekBy(-10000);
		assertEqual([at(session), session.isPlaying()], [15000, true], 'back');
		session.seekBy(10 * MIN);
		assertEqual(at(session), MIN, 'after the end');
	},

	'a page back from the background does not leap ahead'() {
		const session = loaded(10 * MIN);
		session.play();
		session.tick(5 * MIN);
		assertEqual(at(session), 1000, 'at most a second');
	},

	'playing waits for the 2 Hz part it is in'() {
		const session = Logic.createSession(summary(10 * MIN));
		session.play();
		assertEqual([session.tick(100), session.isLoading(), at(session)], [false, true, 0], 'nothing there yet');
		loadAll(session);
		assertEqual([session.tick(100), session.isLoading(), at(session)], [true, false, 100], 'loaded');
	},

	'an alarm mark goes 5 s before it and pauses'() {
		const session = loaded(10 * MIN, { markers: [alarm(2 * MIN, 'ALARM_RAISED'), alarm(2000, 'ALARM_RAISED', { alarmId: 8 })] });
		session.play();
		session.seekToMarker(session.summary().markers[1]);
		assertEqual([at(session), session.isPlaying()], [2 * MIN - 5000, false], 'five seconds before');
		session.seekToMarker(session.summary().markers[0]);
		assertEqual(at(session), 0, 'not before the start');
	},

	// --- interpolation --------------------------------------------------------------------------

	'positions and values are interpolated between the samples'() {
		const session = loaded(10 * MIN);
		const state = session.stateAt(1, T0 + 10250);
		assertNear(state.position.lat, 38 + 10.25 * 0.0001, 1e-9, 'lat');
		assertNear(state.position.altMsl, 1010.25, 1e-6, 'altMsl');
		assertEqual([state.linkStatus, state.ageMs, state.velocity.climbRate], ['ONLINE', 0, 1], 'fresh, climbing');
		assertEqual([state.status, state.battery], [{ mode: 'AUTO', armed: true, missionSeq: 2 }, { percent: 80 }], 'from the sample');
	},

	'values older rows do not have stay unknown'() {
		const state = loaded(MIN).stateAt(1, T0 + 10250);
		assertEqual(state.attitude, { roll: null, pitch: null }, 'attitude');
		const session = Logic.createSession(summary(MIN));
		loadAll(session, { columns: { vd: Array(200).fill(null), missionSeq: Array(200).fill(null) } });
		assertEqual([session.stateAt(1, T0 + 10250).velocity.climbRate, session.stateAt(1, T0 + 10250).status.missionSeq],
			[null, null], 'climb rate and item');
	},

	'headings turn the short way over north'() {
		assertNear(Logic.lerpAngle(359, 1, 0.5), 0, 1e-9, '359 to 1');
		assertNear(Logic.lerpAngle(1, 359, 0.25), 0.5, 1e-9, '1 to 359');
		assertNear(Logic.lerpAngle(350, 20, 0.5), 5, 1e-9, '350 to 20');
		assertNear(Logic.lerpAngle(90, 180, 0.5), 135, 1e-9, '90 to 180');
		assertEqual([Logic.lerpAngle(90, null, 0.5), Logic.lerpAngle(null, 90, 0.5)], [90, null], 'unknown');
	},

	'a gap longer than 3 s is not interpolated: the drone stays, then turns stale and lost'() {
		// Samples up to 60 s, then none until 80 s.
		const session = loaded(10 * MIN, {}, { keep: (offset) => offset <= 60000 || offset >= 80000 });
		const states = [61000, 64000, 72000, 80000].map((offset) => session.stateAt(1, T0 + offset));
		assertEqual(states.map((s) => s.linkStatus), ['ONLINE', 'STALE', 'LOST', 'ONLINE'], 'link');
		assertEqual(states.map((s) => s.ageMs), [1000, 4000, 12000, 0], 'age');
		states.slice(0, 3).forEach((s) => assertNear(s.position.lat, 38.006, 1e-9, 'stays where it was last seen'));
	},

	'a gap of 3 s is interpolated'() {
		const session = loaded(10 * MIN, {}, { keep: (offset) => offset <= 60000 || offset >= 63000 });
		const state = session.stateAt(1, T0 + 61500);
		assertNear(state.position.lat, 38 + 61.5 * 0.0001, 1e-9, 'lat');
		assertEqual(state.linkStatus, 'ONLINE', 'link');
	},

	'the link status has the thresholds of the live state'() {
		assertEqual([0, 2999, 3000, 10000, 10001].map(Logic.linkStatus), ['ONLINE', 'ONLINE', 'STALE', 'STALE', 'LOST'], 'link');
	},

	'interpolation goes over the border of two parts'() {
		const session = loaded(20 * MIN);
		session.seek(T0 + 5 * MIN);
		loadAll(session);
		assertNear(session.stateAt(1, T0 + 5 * MIN - 250).position.lat, 38 + 299.75 * 0.0001, 1e-9, 'lat');
	},

	'until the 2 Hz part is there a 0.2 Hz overview is interpolated too'() {
		const session = Logic.createSession(summary(4 * 60 * MIN));
		const requests = session.wanted(0);
		assertEqual(requests.map((r) => [r.layer, r.hz]), [['detail', 2], ['overview', 0.2]], 'requests');
		session.begin(requests[1]);
		session.addTrack(requests[1], track(requests[1]));
		const state = session.stateAt(1, T0 + 12500);
		assertNear(state.position.lat, 38 + 12.5 * 0.0001, 1e-9, 'lat');
		assertEqual(state.linkStatus, 'ONLINE', 'link');
	},

	'a drone is there only while it was in the operation'() {
		const session = loaded(10 * MIN, { drones: [{ droneId: 1, intervals: [{ from: iso(T0 + MIN), to: iso(T0 + 2 * MIN) }] }] },
			{ keep: (offset) => offset >= 65000 && offset <= 2 * MIN });
		assertEqual([session.stateAt(1, T0 + 30000), session.stateAt(1, T0 + 3 * MIN), session.stateAt(9, T0)],
			[null, null, null], 'outside');
		const before = session.stateAt(1, T0 + 62000);
		assertEqual([before.position, before.linkStatus, before.ageMs], [null, 'LOST', null], 'joined, no data yet');
		assertEqual(session.stateAt(1, T0 + 70000).linkStatus, 'ONLINE', 'inside');
	},

	// --- loading ----------------------------------------------------------------------------------

	'the playhead first, then the overview, then ahead and behind; two requests at a time'() {
		const session = Logic.createSession(summary(60 * MIN));
		session.seek(T0 + 21 * MIN);
		assertEqual(session.wanted(0).length, 2, 'at a time');
		const sent = loadAll(session);
		assertEqual(sent.map((r) => [r.layer, r.index]),
			[['detail', 4], ['overview', 0], ['detail', 5], ['detail', 6], ['detail', 3]], 'order');
		assertEqual([sent[0].from - T0, sent[0].to - T0, sent[0].hz], [20 * MIN, 25 * MIN, 2], 'a part');
		session.begin({ layer: 'detail', index: 9 });
		session.seek(T0 + 40 * MIN);
		assertEqual(session.wanted(0).length, 1, 'one is on its way');
	},

	'faster playing loads further ahead'() {
		assertEqual([1, 4, 10].map((speed) => Logic.detailPlan(2, speed, 100)),
			[[2, 3, 4, 1], [2, 3, 4, 5, 1], [2, 3, 4, 5, 6, 1]], 'plans');
		assertEqual(Logic.detailPlan(0, 1, 1), [0, 1], 'within the operation');
	},

	'at most eight 2 Hz parts are kept, those around the playhead'() {
		const session = Logic.createSession(summary(120 * MIN));
		for (let minute = 0; minute < 120; minute += 5) {
			session.seek(T0 + minute * MIN);
			loadAll(session);
		}
		const length = session.loadedRanges().reduce((sum, range) => sum + range.to - range.from, 0);
		assertEqual(length, 8 * 5 * MIN, 'kept');
		assertEqual(session.isLoading(), false, 'the one at the playhead too');
	},

	'parts get shorter when many drones would pass the samples of one answer'() {
		assertEqual(Logic.partLength(60 * MIN, 1, 10, 100000), 60 * MIN, '10 drones');
		const part = Logic.partLength(60 * MIN, 1, 50, 100000);
		assertEqual([part, part % 5000, part / 1000 * 50 <= 100000], [2000000, 0, true], '50 drones');
	},

	'a failed request is told and tried again after 5 s'() {
		const session = Logic.createSession(summary(4 * MIN));
		const [request] = session.wanted(1000);
		session.begin(request);
		session.fail(request, 'Sunucuya ulaşılamadı', 1000);
		assertEqual(session.error(), 'Sunucuya ulaşılamadı', 'error');
		assertEqual(session.wanted(5000).some((r) => r.layer === 'detail'), false, 'not at once');
		assertEqual(session.wanted(6000).some((r) => r.layer === 'detail'), true, 'later');
		loadAll(session, {}, 6000);
		assertEqual(session.error(), null, 'gone');
	},

	'an operation without any time has nothing to load'() {
		const session = Logic.createSession(summary(0));
		assertEqual([session.wanted(0), session.isLoading(), session.isOverviewLoaded()], [[], false, false], 'empty');
	},

	// --- running operation --------------------------------------------------------------------------

	'a running operation goes on at its end as the summary grows'() {
		const running = (length) => summary(length, { status: 'ACTIVE', ongoing: true });
		const session = Logic.createSession(running(10 * MIN));
		loadAll(session);
		session.seek(T0 + 10 * MIN - 500);
		loadAll(session);
		session.play();
		session.tick(1000);
		assertEqual([at(session), session.isPlaying(), session.isAtEnd()], [10 * MIN, true, false], 'waits at the end');
		assertEqual([session.summaryDue(0), session.summaryDue(4999), session.summaryDue(5000)], [false, false, true], 'due');
		session.update(running(10 * MIN + 5000), 5000);
		const [request] = session.wanted(5000);
		assertEqual([request.layer, request.to - T0], ['detail', 10 * MIN + 5000], 'the last part again');
		loadAll(session, {}, 5000);
		session.tick(1000);
		assertEqual(at(session), 10 * MIN + 1000, 'goes on');
	},

	'far from the end the summary is read every 30 s, and never for an ended operation'() {
		const session = Logic.createSession(summary(10 * MIN, { ongoing: true }));
		assertEqual([session.summaryDue(0), session.summaryDue(5000), session.summaryDue(30000)], [false, false, true], 'running');
		const ended = Logic.createSession(summary(10 * MIN));
		assertEqual([ended.summaryDue(0), ended.summaryDue(MIN)], [false, false], 'ended');
	},

	'a failed summary leaves the replay as it is'() {
		const session = Logic.createSession(summary(10 * MIN, { ongoing: true }));
		session.update(null, 1000);
		assertEqual([session.summary().to - T0, session.summaryDue(2000)], [10 * MIN, false], 'unchanged');
	},

	// --- marks ----------------------------------------------------------------------------------------

	'alarms are marked in their severity, status changes neutral, the end of an alarm not at all'() {
		const markers = [marker(0, 'STARTED'), alarm(20000, 'ALARM_RAISED', { severity: 'WARNING' }),
			alarm(30000, 'ALARM_ESCALATED', { severity: 'CRITICAL' }), alarm(40000, 'ALARM_ACKNOWLEDGED'),
			alarm(50000, 'ALARM_CLEARED'), marker(100000, 'COMPLETED')].map((m) => ({ ...m, at: Date.parse(m.at) }));
		const marks = Logic.timelineMarks(markers, T0, T0 + 100000, 1000);
		assertEqual(marks.map((m) => [m.x, m.kind]), [[0, 'neutral'], [0.2, 'warn'], [0.3, 'crit'], [1, 'neutral']], 'marks');
	},

	'marks on top of each other become one with the highest severity'() {
		const markers = [marker(50000, 'PAUSED'), alarm(50100, 'ALARM_RAISED', { severity: 'WARNING' }),
			alarm(50200, 'ALARM_RAISED', { severity: 'CRITICAL', droneId: 1, peerDroneId: 2, alarmType: 'COLLISION_RISK' })]
			.map((m) => ({ ...m, at: Date.parse(m.at) }));
		const [mark, ...rest] = Logic.timelineMarks(markers, T0, T0 + 100000, 1000);
		assertEqual([rest.length, mark.kind, mark.items.length, mark.main.droneId], [0, 'crit', 3, 1], 'one mark');
		const text = Logic.markText(mark, () => '21:14:32', (id) => `IHA-${id}`, () => 'Çarpışma riski');
		assertEqual(text, '21:14:32 · IHA-1 ↔ IHA-2 · Çarpışma riski +2', 'text');
		assertEqual(Logic.timelineMarks(markers, T0, T0 + 100000, 1000000).length, 3, 'apart when there is room');
	},

	'the lower drone number of a pair comes first'() {
		assertEqual([Logic.markDrones({ droneId: 5, peerDroneId: 2 }), Logic.markDrones({ droneId: 3, peerDroneId: null }),
			Logic.markDrones({ droneId: null, peerDroneId: null })], [[2, 5], [3], []], 'drones');
	},

	'an alarm is active from its raising to its clearing, critical once escalated'() {
		const markers = [alarm(10000, 'ALARM_RAISED', { severity: 'WARNING' }), alarm(20000, 'ALARM_ESCALATED'),
			alarm(30000, 'ALARM_ACKNOWLEDGED'), alarm(40000, 'ALARM_CLEARED')].map((m) => ({ ...m, at: Date.parse(m.at) }));
		const seen = [5000, 15000, 25000, 35000, 45000].map((offset) => {
			const active = Logic.activeAlarms(markers, T0 + offset).get(7);
			return active ? [active.severity, active.acknowledged] : null;
		});
		assertEqual(seen, [null, ['WARNING', false], ['CRITICAL', false], ['CRITICAL', true], null], 'over time');
	},

	'a pair with an active collision alarm carries its recorded distance and no prediction'() {
		const whole = [{ from: iso(T0), to: iso(T0 + MIN) }];
		const session = Logic.createSession(summary(MIN, {
			drones: [1, 2].map((droneId) => ({ droneId, intervals: whole })),
			markers: [alarm(10000, 'ALARM_RAISED', { severity: 'WARNING', droneId: 1, peerDroneId: 2, alarmType: 'COLLISION_RISK' }),
				alarm(20000, 'ALARM_CLEARED')],
		}));
		for (let requests = session.wanted(0); requests.length > 0; requests = session.wanted(0)) {
			requests.forEach((request) => {
				const both = track(request, { droneIds: [1, 2] });
				both.drones[1].lon = both.drones[1].lon.map((lon) => lon + 0.001);
				both.drones[1].altMsl = both.drones[1].altMsl.map((alt) => alt + 12);
				session.begin(request);
				session.addTrack(request, both);
			});
		}
		assertEqual(session.snapshot().conflicts, [], 'before the alarm');
		session.seek(T0 + 15000);
		const [conflict] = session.snapshot().conflicts;
		assertNear(conflict.horizontalM, 87.6, 0.3, 'horizontal');
		assertNear(conflict.verticalM, 12, 1e-6, 'vertical');
		assertEqual([conflict.severity, conflict.stale, conflict.cpa1], ['WARNING', false, null], 'conflict');
		session.seek(T0 + 25000);
		assertEqual(session.snapshot().conflicts, [], 'after it');
	},

	// --- paths, routes, homes -----------------------------------------------------------------------------

	'the trail ends at the drone, is as long as asked and is cut at a gap'() {
		const session = loaded(10 * MIN, {}, { keep: (offset) => offset <= 60000 || offset >= 80000 });
		session.seek(T0 + 100250);
		const all = session.trail(1, Infinity);
		assertEqual(all.length, 2, 'two pieces');
		assertNear(all[0].at(-1)[0], 38.006, 1e-9, 'the first ends before the gap');
		assertNear(all[1].at(-1)[0], 38 + 100.25 * 0.0001, 1e-9, 'the second ends at the drone');
		const short = session.trail(1, 10000);
		assertEqual([short.length, short[0].length], [1, 11], 'ten seconds');
	},

	'the legs of a route follow the mission item'() {
		const route = (loop) => ({ waypoints: [[1, 1, 1], [2, 2, 2], [3, 3, 3]], loop });
		const kinds = (loop, seq) => Logic.routeLegs(route(loop), seq).map((leg) => leg.kind);
		assertEqual(kinds(false, null), ['next', 'next'], 'unknown item');
		assertEqual(kinds(false, 1), ['next', 'next'], 'to the first waypoint');
		assertEqual(kinds(false, 2), ['active', 'next'], 'first leg');
		assertEqual(kinds(false, 3), ['done', 'active'], 'last leg');
		assertEqual(kinds(false, 5), ['done', 'done'], 'landing sequence');
		assertEqual(kinds(true, 4), ['done', 'done', 'active'], 'closing leg of a loop');
		assertEqual(Logic.routeLegs({ waypoints: [[1, 1, 1]], loop: false }, 1), [], 'a single point');
	},

	'the route and the home of the moment'() {
		const route = (from, to, type) => ({ droneId: 1, from: iso(T0 + from), to: iso(T0 + to), commandId: type, type, loop: false,
			waypoints: [[1, 1, 1]] });
		const session = loaded(MIN, { routes: [route(5000, 20000, 'ROUTE'), route(20000, 30000, 'GOTO')],
			homes: [{ droneId: 1, at: iso(T0 + 2000), lat: 1, lon: 1 }, { droneId: 1, at: iso(T0 + 40000), lat: 2, lon: 2 }] });
		const seen = [0, 10000, 20000, 45000].map((offset) => {
			session.seek(T0 + offset);
			return [session.routeAt(1)?.type ?? null, session.homeAt(1).lat];
		});
		assertEqual(seen, [[null, 1], ['ROUTE', 1], ['GOTO', 1], [null, 2]], 'over time');
	},

	'the zones of the moment: drawn by then, not deleted yet, within their validity'() {
		const zone = (id, times) => ({ id, name: `B${id}`, active: true, createdAt: iso(T0 - MIN), deletedAt: null, validFrom: null,
			validUntil: null, floorM: 0, ceilingM: null, altitudeRef: 'AGL', ...times });
		const session = loaded(MIN, { zones: [zone(1, {}), zone(2, { deletedAt: iso(T0 + 20000) }), zone(3, { createdAt: iso(T0 + 10000) }),
			zone(4, { validFrom: iso(T0 + 15000), validUntil: iso(T0 + 30000) }), zone(5, { active: false })] });
		const seen = [0, 10000, 19999, 20000, 30000].map((offset) => {
			session.seek(T0 + offset);
			return session.zonesAt().map((z) => z.id);
		});
		assertEqual(seen, [[1, 2, 5], [1, 2, 3, 5], [1, 2, 3, 4, 5], [1, 3, 4, 5], [1, 3, 5]], 'over time');
		assertEqual(loaded(MIN).zonesAt(), [], 'an older core sends none');
	},

	'the way has the altitudes, and its first position is the start'() {
		const session = loaded(MIN);
		session.seek(T0 + 30250);
		assertEqual(session.trail(1, Infinity)[0].every((point) => point[2] === 100), true, 'altitudes');
		assertEqual(session.startOf(1), { lat: 38, lon: 39 }, 'start');
		assertEqual(session.startOf(9), null, 'an unknown drone');
	},

	// --- keys ------------------------------------------------------------------------------------------------

	'P, the arrows and the brackets are the replay\'s; Space is not'() {
		assertEqual(Logic.keyAction({ key: 'p' }), { action: 'toggle' }, 'P');
		assertEqual([Logic.keyAction({ key: 'ArrowLeft' }).ms, Logic.keyAction({ key: 'ArrowRight' }).ms], [-10000, 10000], 'arrows');
		assertEqual(Logic.keyAction({ key: 'ArrowRight', shiftKey: true }).ms, 60000, 'shift');
		assertEqual([Logic.keyAction({ key: '[' }).step, Logic.keyAction({ key: ']' }).step], [-1, 1], 'brackets');
		assertEqual(Logic.keyAction({ key: ']', ctrlKey: true, altKey: true }), { action: 'speed', step: 1 }, 'AltGr');
		assertEqual([' ', 'f', 'a', 'Escape', '1'].map((key) => Logic.keyAction({ key })), [null, null, null, null, null], 'others');
		assertEqual(Logic.keyAction({ key: 'p', ctrlKey: true }), null, 'Ctrl+P prints');
	},

};
globalThis.tests = tests;
