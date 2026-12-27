package com.otonomc3.core.replay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.operation.service.OperationEventType;
import com.otonomc3.core.replay.dto.ReplayIntervalDto;
import com.otonomc3.core.replay.dto.ReplayMarkerDto;
import com.otonomc3.core.replay.dto.ReplayMarkerType;
import com.otonomc3.core.replay.dto.ReplayRouteDto;
import com.otonomc3.core.replay.persistence.ReplayRepository.AlarmRow;
import com.otonomc3.core.replay.persistence.ReplayRepository.CommandRow;
import com.otonomc3.core.replay.persistence.ReplayRepository.EventRow;
import com.otonomc3.core.replay.persistence.ReplayRepository.MemberRow;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** What the replay derives from the log and the commands, without the database. */
class ReplayTimelineTest {

	private static final Instant FROM = Instant.parse("2026-12-27T10:00:00Z");
	private static final Instant TO = FROM.plusSeconds(3600);
	private static final JsonMapper JSON = JsonMapper.builder().build();

	// --- Membership ----------------------------------------------------------------------

	@Test
	void aDroneAddedBeforeTheStartCountsFromTheStartAndOneRemovedStopsThere() {
		List<EventRow> events = List.of(
				event(-600, OperationEventType.DRONE_JOINED, 1, null, "IHA-1 operasyona eklendi (görev 3)"),
				event(-600, OperationEventType.DRONE_JOINED, 2, null, "IHA-2 operasyona eklendi (yedek)"),
				event(600, OperationEventType.DRONE_LEFT, 2, null, "IHA-2 operasyondan çıkarıldı"),
				event(1200, OperationEventType.DRONE_JOINED, 2, null, "IHA-2 operasyona eklendi (yedek)"),
				event(1800, OperationEventType.DRONE_JOINED, 3, null, "IHA-3 operasyona eklendi (yedek)"));

		Map<Integer, List<ReplayIntervalDto>> membership = ReplayTimeline.membership(events,
				List.of(new MemberRow(1, FROM.minusSeconds(600)), new MemberRow(2, FROM.plusSeconds(1200)),
						new MemberRow(3, FROM.plusSeconds(1800))), FROM, TO);

		assertThat(membership).containsOnlyKeys(1, 2, 3);
		assertThat(membership.get(1)).containsExactly(interval(0, 3600));
		assertThat(membership.get(2)).containsExactly(interval(0, 600), interval(1200, 3600));
		assertThat(membership.get(3)).containsExactly(interval(1800, 3600));
	}

	@Test
	void aMemberWithoutLogRowsCountsForTheWholeWindowAndALeaveWithoutAJoinFromTheStart() {
		Map<Integer, List<ReplayIntervalDto>> membership = ReplayTimeline.membership(
				List.of(event(900, OperationEventType.DRONE_LEFT, 5, null, "IHA-5 operasyondan çıkarıldı")),
				List.of(new MemberRow(4, FROM.minusSeconds(60))), FROM, TO);

		assertThat(membership.get(4)).containsExactly(interval(0, 3600));
		assertThat(membership.get(5)).containsExactly(interval(0, 900));
	}

	@Test
	void aDroneThatLeftBeforeTheStartIsNotInTheReplay() {
		Map<Integer, List<ReplayIntervalDto>> membership = ReplayTimeline.membership(List.of(
				event(-900, OperationEventType.DRONE_JOINED, 6, null, "IHA-6 operasyona eklendi (yedek)"),
				event(-300, OperationEventType.DRONE_LEFT, 6, null, "IHA-6 operasyondan çıkarıldı")),
				List.of(), FROM, TO);

		assertThat(membership).isEmpty();
	}

	// --- Pauses --------------------------------------------------------------------------

	@Test
	void pausesLastUntilTheResumeOrTheEnd() {
		List<EventRow> events = List.of(
				status(0, "Operasyon başlatıldı"),
				status(600, "Operasyon duraklatıldı"),
				status(900, "Operasyon devam ettirildi"),
				status(3000, "Operasyon duraklatıldı"));

		assertThat(ReplayTimeline.pauses(events, FROM, TO)).containsExactly(interval(600, 900), interval(3000, 3600));
	}

	// --- Markers -------------------------------------------------------------------------

	@Test
	void alarmAndStatusRowsBecomeMarkersWithTheirSeverity() {
		List<EventRow> events = List.of(
				status(0, "Operasyon başlatıldı"),
				event(100, OperationEventType.ALARM, 3, "11", "IHA-3: Uyarı: Batarya %28"),
				event(200, OperationEventType.ALARM, 3, "11", "IHA-3: Alarm kritik seviyeye yükseldi: Batarya %14"),
				event(250, OperationEventType.ALARM, 3, "11", "IHA-3: Alarm onaylandı: Batarya %14"),
				event(300, OperationEventType.ALARM, 3, "11", "IHA-3: Alarm kapandı: Batarya %14"),
				event(400, OperationEventType.COMMAND, 3, "x", "IHA-3: Eve dön komutu verildi"),
				event(3600, OperationEventType.ALARM, 1, "99", "eski bir metin"),
				// Written a moment after ended_at: still the replay's, on its edge.
				event(3601, OperationEventType.STATUS_CHANGED, null, null, "Operasyon tamamlandı"));
		Map<Long, AlarmRow> alarms = Map.of(11L, new AlarmRow(11, 3, null, AlarmType.LOW_BATTERY,
				AlarmSeverity.CRITICAL), 99L, new AlarmRow(99, 1, null, AlarmType.LINK, AlarmSeverity.WARNING));

		List<ReplayMarkerDto> markers = ReplayTimeline.markers(events, alarms, FROM, TO);

		assertThat(markers).extracting(ReplayMarkerDto::at, ReplayMarkerDto::type, ReplayMarkerDto::severity,
				ReplayMarkerDto::droneId, ReplayMarkerDto::alarmId, ReplayMarkerDto::alarmType)
				.containsExactly(
						tuple(FROM, ReplayMarkerType.STARTED, null, null, null, null),
						tuple(at(100), ReplayMarkerType.ALARM_RAISED, AlarmSeverity.WARNING, 3, 11L, AlarmType.LOW_BATTERY),
						tuple(at(200), ReplayMarkerType.ALARM_ESCALATED, AlarmSeverity.CRITICAL, 3, 11L,
								AlarmType.LOW_BATTERY),
						tuple(at(250), ReplayMarkerType.ALARM_ACKNOWLEDGED, null, 3, 11L, AlarmType.LOW_BATTERY),
						tuple(at(300), ReplayMarkerType.ALARM_CLEARED, null, 3, 11L, AlarmType.LOW_BATTERY),
						tuple(TO, ReplayMarkerType.ALARM, AlarmSeverity.WARNING, 1, 99L, AlarmType.LINK),
						tuple(TO, ReplayMarkerType.COMPLETED, null, null, null, null));
	}

	@Test
	void aPairsRaisedMarkerIsAWarningWhenItWasEscalatedLaterElseItsStoredSeverity() {
		List<EventRow> events = List.of(
				event(100, OperationEventType.ALARM, 1, "21", "IHA-1 ↔ IHA-2: Çarpışma riski oluştu: 18 sn"),
				event(110, OperationEventType.ALARM, 1, "21", "IHA-1 ↔ IHA-2: Çarpışma riski kritik: 9 sn"),
				event(500, OperationEventType.ALARM, 3, "22", "IHA-3 ↔ IHA-4: Çarpışma riski oluştu: 6 sn"));
		Map<Long, AlarmRow> alarms = Map.of(
				21L, new AlarmRow(21, 1, 2, AlarmType.COLLISION_RISK, AlarmSeverity.WARNING),
				22L, new AlarmRow(22, 3, 4, AlarmType.COLLISION_RISK, AlarmSeverity.CRITICAL));

		assertThat(ReplayTimeline.markers(events, alarms, FROM, TO))
				.extracting(ReplayMarkerDto::type, ReplayMarkerDto::severity, ReplayMarkerDto::peerDroneId)
				.containsExactly(
						tuple(ReplayMarkerType.ALARM_RAISED, AlarmSeverity.WARNING, 2),
						tuple(ReplayMarkerType.ALARM_ESCALATED, AlarmSeverity.CRITICAL, 2),
						tuple(ReplayMarkerType.ALARM_RAISED, AlarmSeverity.CRITICAL, 4));
	}

	/** The stored severity is the last one: the alarm had fallen back to WARNING before it cleared. */
	@Test
	void aPairsAlarmRaisedAsCriticalStaysCriticalThoughItsStoredSeverityFell() {
		List<EventRow> events = List.of(event(100, OperationEventType.ALARM, 1, "21",
				"IHA-1 ↔ IHA-2: Çarpışma riski oluştu (kritik): Şu an 30 m yatay"));
		Map<Long, AlarmRow> alarms = Map.of(21L,
				new AlarmRow(21, 1, 2, AlarmType.COLLISION_RISK, AlarmSeverity.WARNING));

		assertThat(ReplayTimeline.markers(events, alarms, FROM, TO))
				.extracting(ReplayMarkerDto::type, ReplayMarkerDto::severity)
				.containsExactly(tuple(ReplayMarkerType.ALARM_RAISED, AlarmSeverity.CRITICAL));
	}

	@Test
	void rowsWellOutsideTheWindowAreNoMarkers() {
		List<EventRow> events = List.of(event(-60, OperationEventType.ALARM, 1, "5", "IHA-1: Uyarı: x"),
				event(3700, OperationEventType.ALARM, 1, "5", "IHA-1: Alarm kapandı: x"));

		assertThat(ReplayTimeline.markers(events, Map.of(), FROM, TO)).isEmpty();
	}

	// --- Routes --------------------------------------------------------------------------

	@Test
	void aRouteLastsUntilTheNextMovementCommandAndResumeBringsTheMissionBack() {
		UUID mission = UUID.randomUUID();
		UUID gotoId = UUID.randomUUID();
		List<CommandRow> commands = List.of(
				// Before the window: the mission in effect at the start.
				command(mission, CommandType.MISSION_UPLOAD, -300,
						"{\"waypoints\": [[38.61, 39.28, 100], [38.62, 39.29, 120]], \"loop\": true, \"altFrame\": \"TERRAIN\"}"),
				command(gotoId, CommandType.GOTO, 600, "{\"lat\": 38.63, \"lon\": 39.30, \"alt\": 90, \"altFrame\": \"RELATIVE\"}"),
				command(UUID.randomUUID(), CommandType.RESUME_MISSION, 900, "{}"),
				command(UUID.randomUUID(), CommandType.RTL, 2400, "{}"));

		List<ReplayRouteDto> routes = ReplayTimeline.routes(2, commands, FROM, TO, JSON);

		assertThat(routes).extracting(ReplayRouteDto::from, ReplayRouteDto::to, ReplayRouteDto::commandId,
				ReplayRouteDto::type, ReplayRouteDto::altFrame, ReplayRouteDto::loop)
				.containsExactly(
						tuple(FROM, at(600), mission, CommandType.MISSION_UPLOAD, "TERRAIN", true),
						tuple(at(600), at(900), gotoId, CommandType.GOTO, "RELATIVE", false),
						tuple(at(900), at(2400), mission, CommandType.MISSION_UPLOAD, "TERRAIN", true));
		assertThat(routes.get(0).waypoints()).containsExactly(List.of(38.61, 39.28, 100.0), List.of(38.62, 39.29, 120.0));
		assertThat(routes.get(1).waypoints()).containsExactly(List.of(38.63, 39.30, 90.0));
	}

	@Test
	void aRouteStillFlownAtTheEndLastsToTheEndAndUnreadableParamsAreSkipped() {
		List<CommandRow> commands = List.of(
				command(UUID.randomUUID(), CommandType.ROUTE, 100, "{\"waypoints\": [[38.6, 39.2, 80]]}"),
				command(UUID.randomUUID(), CommandType.ROUTE, 200, "{\"waypoints\": \"bozuk\"}"),
				command(UUID.randomUUID(), CommandType.ROUTE, 300, "{\"waypoints\": [[38.7, 39.3, 70]]}"),
				// After the window: ignored.
				command(UUID.randomUUID(), CommandType.RTL, 4000, "{}"));

		assertThat(ReplayTimeline.routes(2, commands, FROM, TO, JSON))
				.extracting(ReplayRouteDto::from, ReplayRouteDto::to, ReplayRouteDto::altFrame)
				.containsExactly(tuple(at(100), at(200), "RELATIVE"), tuple(at(300), TO, "RELATIVE"));
	}

	// --- Helpers -------------------------------------------------------------------------

	private static Instant at(long seconds) {
		return FROM.plusSeconds(seconds);
	}

	private static ReplayIntervalDto interval(long from, long to) {
		return new ReplayIntervalDto(at(from), at(to));
	}

	private static EventRow event(long seconds, OperationEventType type, Integer droneId, String refId,
			String summary) {
		return new EventRow(at(seconds), type, droneId, refId, summary);
	}

	private static EventRow status(long seconds, String summary) {
		return event(seconds, OperationEventType.STATUS_CHANGED, null, null, summary);
	}

	private static CommandRow command(UUID id, CommandType type, long seconds, String params) {
		return new CommandRow(id, 2, type, params, at(seconds).minusMillis(200), at(seconds));
	}

}
