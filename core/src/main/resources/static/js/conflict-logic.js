'use strict';

/*
 * The texts and rules of the collision warning between two drones (COLLISION_RISK; docs/design/carpisma-uyarisi.md,
 * section 5): the alarm card's title and detail line, the selected drone's card line, the map labels, which pairs
 * are drawn, and which cleared alarms stay in the stack until acknowledged (decision 4). The live geometry is the
 * core's /topic/conflicts list (ConflictDto: droneId, peerDroneId, alarmId, severity, tCpaS, tLosS, horizontalM,
 * verticalM, cpaHorizontalM, cpaVerticalM, cpa1, cpa2, stale, computedAt). No DOM, so it can be tested on its own
 * (src/test/resources/js/conflict-logic.test.js, run by ConflictLogicJsTest). Exposed as window.OtonomConflict
 * (globalThis.OtonomConflict outside a browser).
 *
 * It only warns; nothing is sent to a drone. The closest approach is predicted (in straight lines, along an arc
 * while a drone turns): its texts say "Tahmini".
 *
 * Also the check before a command (section 3.7): the warning lines and the "+30 m irtifayla gönder" choice of the
 * GOTO, mission and operation confirmations, from the core's CommandConflictDto list (droneId, peerDroneId, kind,
 * distanceM, verticalM, raiseM, raisedClear, message). It never blocks a command.
 */
(function (root) {
	const TYPE = 'COLLISION_RISK';
	const TYPE_LABEL = 'Çarpışma riski';
	/** Below this t_cpa the pair is passing: no seconds, no predicted point. */
	const PASSING_S = 0.5;
	/** A cleared collision alarm found on reload stays latched only when it cleared this recently. */
	const LATCH_RELOAD_WINDOW_MS = 60 * 60 * 1000;

	function isPair(alarm) {
		return alarm?.peerDroneId != null;
	}

	/** The alarm is one of this drone's: its own, or a pair it is either drone of. */
	function involves(alarm, droneId) {
		return alarm.droneId === droneId || (isPair(alarm) && alarm.peerDroneId === droneId);
	}

	/** The other drone of a pair alarm, seen from this one. */
	function peerOf(alarm, droneId) {
		return alarm.droneId === droneId ? alarm.peerDroneId : alarm.droneId;
	}

	function metres(value) {
		return `${Math.round(value)} m`;
	}

	function seconds(value) {
		return `${Math.max(1, Math.round(value))} sn`;
	}

	function isPassing(conflict) {
		return !(conflict.tCpaS >= PASSING_S);
	}

	/** Seconds since the conflict was computed, for "son veri: 6 sn önce". */
	function ageS(conflict, nowMs) {
		return Math.max(0, Math.round((nowMs - Date.parse(conflict.computedAt)) / 1000));
	}

	function staleText(conflict, nowMs) {
		return `son veri: ${ageS(conflict, nowMs)} sn önce`;
	}

	/**
	 * The time part after the type: " 18 sn", " · geçiyor", or nothing. Nothing without a live conflict or with
	 * stale data: an old second is never shown as if it were live.
	 */
	function timeSuffix(conflict) {
		if (!conflict || conflict.stale) {
			return '';
		}
		return isPassing(conflict) ? ' · geçiyor' : ` ${seconds(conflict.tCpaS)}`;
	}

	/**
	 * The alarm card's title: "IHA-1 ↔ IHA-2 · Çarpışma riski 18 sn". label(droneId) gives "IHA-1". A latched
	 * (cleared) alarm has no seconds.
	 */
	function title(alarm, conflict, label, latched = false) {
		return `${label(alarm.droneId)} ↔ ${label(alarm.peerDroneId)} · ${TYPE_LABEL}${latched ? '' : timeSuffix(conflict)}`;
	}

	/**
	 * The alarm card's detail line from the live conflict, or null (then the stored message is shown):
	 * "Şu an 790 m / 6 m · en yakın 35 m yatay, 5 m dikey", while passing "Şu an 790 m / 6 m · yaklaşma geçiyor".
	 * Stale data adds "son veri: 6 sn önce".
	 */
	function detail(conflict, nowMs) {
		if (!conflict) {
			return null;
		}
		const now = `Şu an ${metres(conflict.horizontalM)} / ${metres(conflict.verticalM)}`;
		const text = isPassing(conflict) ? `${now} · yaklaşma geçiyor`
			: `${now} · en yakın ${metres(conflict.cpaHorizontalM)} yatay, ${metres(conflict.cpaVerticalM)} dikey`;
		return conflict.stale ? `${text} · ${staleText(conflict, nowMs)}` : text;
	}

	/** The selected drone's card line: "Çarpışma riski: IHA-2 · 18 sn" (the other drone of the pair). */
	function cardLine(alarm, conflict, droneId, label) {
		const time = timeSuffix(conflict).replace(/^ (· )?/, '');
		const peer = `${TYPE_LABEL}: ${label(peerOf(alarm, droneId))}`;
		return time ? `${peer} · ${time}` : peer;
	}

	/** The label in the middle of the line between the two drones: "790 m · Δ6 m". */
	function lineLabel(conflict, nowMs) {
		const text = `${metres(conflict.horizontalM)} · Δ${metres(conflict.verticalM)}`;
		return conflict.stale ? `${text} · ${staleText(conflict, nowMs)}` : text;
	}

	/** The label of the predicted closest approach (◇): "Tahmini yaklaşma 18 sn · 35 m / 5 m". */
	function approachLabel(conflict, nowMs) {
		const text = `Tahmini yaklaşma ${seconds(conflict.tCpaS)} · ${metres(conflict.cpaHorizontalM)} / ${metres(conflict.cpaVerticalM)}`;
		return conflict.stale ? `${text} · ${staleText(conflict, nowMs)}` : text;
	}

	/** The predicted closest approach (dashed lines and ◇) is drawn only before it is reached. */
	function showsApproach(conflict) {
		return !isPassing(conflict) && conflict.cpa1 != null && conflict.cpa2 != null;
	}

	/** The middle of the two predicted positions, where the ◇ goes. */
	function approachPoint(conflict) {
		return { lat: (conflict.cpa1.lat + conflict.cpa2.lat) / 2, lon: (conflict.cpa1.lon + conflict.cpa2.lon) / 2 };
	}

	/**
	 * The conflicts to draw: only those whose alarm is active in the alarm list (activeAlarms: id -> alarm). Nothing
	 * is drawn without a risk (DESIGN.md 1.1).
	 */
	function drawable(conflicts, activeAlarms) {
		return (conflicts ?? []).filter((conflict) => {
			const alarm = activeAlarms.get(conflict.alarmId);
			return alarm != null && alarm.active !== false && alarm.type === TYPE;
		});
	}

	/** The live conflict of each alarm id. */
	function byAlarm(conflicts) {
		return new Map((conflicts ?? []).map((conflict) => [conflict.alarmId, conflict]));
	}

	/**
	 * A collision alarm that cleared while unacknowledged stays in the stack, faded and marked "GEÇTİ", until it is
	 * acknowledged, if it was ever CRITICAL (decision 4). wasCritical: this page saw it CRITICAL.
	 */
	function latchesOnClear(alarm, wasCritical) {
		return alarm.type === TYPE && !alarm.active && !alarm.acknowledged
			&& (wasCritical || alarm.severity === 'CRITICAL');
	}

	/**
	 * The same for a cleared alarm read on (re)load: only its last severity is known, and only one that cleared
	 * within LATCH_RELOAD_WINDOW_MS, so an old one does not come back days later.
	 */
	function latchesOnLoad(alarm, nowMs) {
		return latchesOnClear(alarm, false) && alarm.clearedAt != null
			&& nowMs - Date.parse(alarm.clearedAt) <= LATCH_RELOAD_WINDOW_MS;
	}

	// --- Check before a command (CommandConflictDto) ------------------------------------------

	/** The warning lines of a confirmation, one per conflict; none when there are none. */
	function commandWarnings(conflicts, label) {
		return (conflicts ?? []).map((conflict) => (label
			? `Çakışma uyarısı (${label(conflict.droneId)}): ${conflict.message}`
			: `Çakışma uyarısı: ${conflict.message}`));
	}

	/** How much higher the confirmation offers to send (the core's command-check-raise-m), or null without conflicts. */
	function raiseM(conflicts) {
		return conflicts?.length ? conflicts[0].raiseM : null;
	}

	/** The label of the raise button: "+30 m irtifayla gönder" (upper-cased by the page). */
	function raiseLabel(conflicts) {
		const metres = raiseM(conflicts);
		return metres == null ? null : `+${Math.round(metres)} m irtifayla gönder`;
	}

	/** Said under the warnings when the raise does not clear every one: which drones stay in the band. */
	function raiseNote(conflicts, label) {
		const left = [...new Set((conflicts ?? []).filter((c) => !c.raisedClear).map((c) => c.peerDroneId))];
		if (left.length === 0) {
			return null;
		}
		return `+${Math.round(raiseM(conflicts))} m ile de ${left.map(label).join(', ')} aynı irtifa bandında kalır`;
	}

	/** The altOffsetsM of an operation start: every warned drone raised. */
	function raiseOffsets(conflicts) {
		const offsets = {};
		(conflicts ?? []).forEach((conflict) => {
			offsets[conflict.droneId] = conflict.raiseM;
		});
		return offsets;
	}

	/** A GOTO's params raised, at most maxAlt. */
	function raisedGoto(params, conflicts, maxAlt) {
		return { ...params, alt: Math.min(maxAlt, params.alt + raiseM(conflicts)) };
	}

	root.OtonomConflict = {
		TYPE,
		TYPE_LABEL,
		LATCH_RELOAD_WINDOW_MS,
		isPair,
		involves,
		peerOf,
		title,
		detail,
		cardLine,
		lineLabel,
		approachLabel,
		showsApproach,
		approachPoint,
		drawable,
		byAlarm,
		latchesOnClear,
		latchesOnLoad,
		commandWarnings,
		raiseM,
		raiseLabel,
		raiseNote,
		raiseOffsets,
		raisedGoto,
	};
})(typeof window !== 'undefined' ? window : globalThis);
