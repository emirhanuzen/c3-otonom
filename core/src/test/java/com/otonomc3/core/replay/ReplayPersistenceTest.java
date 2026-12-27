package com.otonomc3.core.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.geofence.service.AltitudeReference;
import com.otonomc3.core.geofence.service.GeofenceKind;
import com.otonomc3.core.mission.service.DroneMissionService;
import com.otonomc3.core.replay.dto.ReplayDroneDto;
import com.otonomc3.core.replay.dto.ReplayDroneTrackDto;
import com.otonomc3.core.replay.dto.ReplayDto;
import com.otonomc3.core.replay.dto.ReplayHomeDto;
import com.otonomc3.core.replay.dto.ReplayIntervalDto;
import com.otonomc3.core.replay.dto.ReplayMarkerDto;
import com.otonomc3.core.replay.dto.ReplayMarkerType;
import com.otonomc3.core.replay.dto.ReplayRouteDto;
import com.otonomc3.core.replay.dto.ReplayTrackDto;
import com.otonomc3.core.replay.dto.ReplayZoneDto;
import com.otonomc3.core.replay.service.ReplayService;
import com.otonomc3.core.telemetry.messaging.TelemetryListener;
import com.otonomc3.core.telemetry.service.TelemetryService;
import com.otonomc3.core.telemetry.service.TelemetryStats;
import com.otonomc3.core.testsupport.LoggedInUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * The flight replay against the real PostGIS database (V14 and the replay's queries). One completed operation of
 * 120 s with drones 9501..9503 is written straight into the tables; every row is deleted afterwards.
 *
 * <p>Timeline (seconds from the start): 9501 is in it all along, flies 10 Hz with a gap from 20 to 30 s, has a
 * low battery alarm (warning at 20, critical at 25, cleared at 35), a mission until 60, a route until the RTL at
 * 100 and a new home from 80. 9502 joins at 30. 9503 leaves at 90 (and keeps sending). Paused from 40 to 50.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(LoggedInUser.class)
class ReplayPersistenceTest {

	private static final int D1 = 9501;
	private static final int D2 = 9502;
	private static final int D3 = 9503;
	private static final int LISTENED = 9504;
	private static final Instant FROM = Instant.parse("2026-11-15T09:00:00Z");
	private static final Instant TO = FROM.plusSeconds(120);

	@Autowired
	private ReplayService service;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper jsonMapper;

	@Autowired
	private TelemetryService telemetryService;

	@Autowired
	private TelemetryStats telemetryStats;

	@Autowired
	private DroneMissionService droneMissionService;

	private long operationId;
	private long alarmId;
	private final List<Long> operations = new ArrayList<>();
	private final List<Long> zoneIds = new ArrayList<>();
	private final UUID mission = UUID.randomUUID();
	private final UUID route = UUID.randomUUID();

	@BeforeEach
	void seed() {
		operationId = operation("Tekrar testi", "COMPLETED", FROM, TO);
		member(operationId, D1, -60);
		member(operationId, D2, 30);

		event(-60, "DRONE_JOINED", D1, null, "IHA-9501 operasyona eklendi (görev 1)");
		event(-50, "DRONE_JOINED", D3, null, "IHA-9503 operasyona eklendi (yedek)");
		event(0.01, "STATUS_CHANGED", null, null, "Operasyon başlatıldı");
		event(30, "DRONE_JOINED", D2, null, "IHA-9502 operasyona eklendi (yedek)");
		event(40, "STATUS_CHANGED", null, null, "Operasyon duraklatıldı");
		event(50, "STATUS_CHANGED", null, null, "Operasyon devam ettirildi");
		event(90, "DRONE_LEFT", D3, null, "IHA-9503 operasyondan çıkarıldı");
		event(120.004, "STATUS_CHANGED", null, null, "Operasyon tamamlandı");

		alarmId = jdbc.queryForObject("SELECT nextval('alarm_id_seq')", Long.class);
		jdbc.update("INSERT INTO alarm (id, drone_id, type, severity, message, raised_at, updated_at, cleared_at) "
				+ "VALUES (?, ?, 'LOW_BATTERY', 'CRITICAL', 'Batarya %14', ?, ?, ?)", alarmId, D1, ts(20), ts(25),
				ts(35));
		event(20, "ALARM", D1, Long.toString(alarmId), "IHA-9501: Uyarı: Batarya %28");
		event(25, "ALARM", D1, Long.toString(alarmId), "IHA-9501: Alarm kritik seviyeye yükseldi: Batarya %14");
		event(35, "ALARM", D1, Long.toString(alarmId), "IHA-9501: Alarm kapandı: Batarya %14");

		command(mission, D1, CommandType.MISSION_UPLOAD, -30,
				"{\"waypoints\": [[38.61, 39.28, 100], [38.62, 39.29, 120]], \"loop\": false, \"altFrame\": \"RELATIVE\"}");
		command(route, D1, CommandType.ROUTE, 60, "{\"waypoints\": [[38.63, 39.30, 90]], \"altFrame\": \"TERRAIN\"}");
		command(UUID.randomUUID(), D1, CommandType.RTL, 100, "{}");

		telemetry(D1, 0, 1199, 200, 299);
		telemetry(D2, 300, 1199, -1, -1);
		telemetry(D3, 0, 1199, -1, -1);
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM telemetry WHERE drone_id IN (?, ?, ?, ?)", D1, D2, D3, LISTENED);
		jdbc.update("DELETE FROM command WHERE drone_id IN (?, ?, ?)", D1, D2, D3);
		jdbc.update("DELETE FROM alarm WHERE drone_id IN (?, ?, ?)", D1, D2, D3);
		zoneIds.forEach(id -> jdbc.update("DELETE FROM geofence WHERE id = ?", id));
		operations.forEach(id -> jdbc.update("DELETE FROM operation WHERE id = ?", id));
	}

	// --- The summary ---------------------------------------------------------------------

	@Test
	void theSummaryTellsWhoFlewWhenTheMarkersRoutesAndHomes() {
		ReplayDto replay = service.replay(operationId);

		assertThat(replay.from()).isEqualTo(FROM);
		assertThat(replay.to()).isEqualTo(TO);
		assertThat(replay.ongoing()).isFalse();
		assertThat(replay.drones()).extracting(ReplayDroneDto::droneId, ReplayDroneDto::intervals).containsExactly(
				tuple(D1, List.of(interval(0, 120))),
				tuple(D2, List.of(interval(30, 120))),
				tuple(D3, List.of(interval(0, 90))));
		assertThat(replay.pauses()).containsExactly(interval(40, 50));

		assertThat(replay.markers()).extracting(ReplayMarkerDto::type, ReplayMarkerDto::severity,
				ReplayMarkerDto::droneId).containsExactly(
						tuple(ReplayMarkerType.STARTED, null, null),
						tuple(ReplayMarkerType.ALARM_RAISED, AlarmSeverity.WARNING, D1),
						tuple(ReplayMarkerType.ALARM_ESCALATED, AlarmSeverity.CRITICAL, D1),
						tuple(ReplayMarkerType.ALARM_CLEARED, null, D1),
						tuple(ReplayMarkerType.PAUSED, null, null),
						tuple(ReplayMarkerType.RESUMED, null, null),
						tuple(ReplayMarkerType.COMPLETED, null, null));
		assertThat(replay.markers().get(1).at()).isEqualTo(at(20));
		assertThat(replay.markers().getLast().at()).isEqualTo(TO);
		assertThat(replay.markers().get(1).alarmId()).isEqualTo(alarmId);

		assertThat(replay.routes()).extracting(ReplayRouteDto::droneId, ReplayRouteDto::from, ReplayRouteDto::to,
				ReplayRouteDto::commandId, ReplayRouteDto::altFrame).containsExactly(
						tuple(D1, FROM, at(60), mission, "RELATIVE"),
						tuple(D1, at(60), at(100), route, "TERRAIN"));

		assertThat(replay.homes()).filteredOn(home -> home.droneId() == D1)
				.extracting(ReplayHomeDto::at, ReplayHomeDto::lat, ReplayHomeDto::rtlAltitudeM)
				.containsExactly(tuple(FROM, 38.6125, null), tuple(at(80), 38.62, null));
	}

	@Test
	void aChangedRtlAltitudeIsANewEntryOfTheHomes() {
		jdbc.update("UPDATE telemetry SET rtl_altitude_m = CASE WHEN ts < ? THEN 130 ELSE 150 END WHERE drone_id = ?",
				ts(40), D3);

		assertThat(service.replay(operationId).homes()).filteredOn(home -> home.droneId() == D3)
				.extracting(ReplayHomeDto::at, ReplayHomeDto::lat, ReplayHomeDto::rtlAltitudeM)
				.containsExactly(tuple(FROM, 38.6125, 130.0), tuple(at(40), 38.6125, 150.0), tuple(at(80), 38.62, 150.0));
	}

	@Test
	void theSummaryHasTheZonesOfTheTimeAlsoThoseDeletedSince() {
		long deleted = zone("silinmiş", -3600, 60.0, null, null);
		long kept = zone("duran", 30, null, null, null);
		long expiring = zone("süreli", -3600, null, -60.0, 45.0);
		zone("önce silinmiş", -3600, -10.0, null, null);
		zone("sonra eklenmiş", 121, null, null, null);
		zone("süresi önce bitmiş", -3600, null, null, -1.0);
		zone("sonra başlayan", -3600, null, 121.0, null);
		jdbc.update("UPDATE geofence SET floor_m = 50, ceiling_m = 300, altitude_ref = 'MSL' WHERE id = ?", deleted);

		List<ReplayZoneDto> zones = service.replay(operationId).zones().stream()
				.filter(zone -> zoneIds.contains(zone.id())).toList();

		assertThat(zones).extracting(ReplayZoneDto::id, ReplayZoneDto::createdAt, ReplayZoneDto::deletedAt,
				ReplayZoneDto::validFrom, ReplayZoneDto::validUntil).containsExactlyInAnyOrder(
						tuple(deleted, at(-3600), at(60), null, null),
						tuple(kept, at(30), null, null, null),
						tuple(expiring, at(-3600), null, at(-60), at(45)));
		assertThat(zones).filteredOn(zone -> zone.id() == deleted).singleElement().satisfies(zone -> {
			assertThat(zone.name()).isEqualTo("silinmiş");
			assertThat(zone.kind()).isEqualTo(GeofenceKind.TEMPORARY);
			assertThat(zone.floorM()).isEqualTo(50.0);
			assertThat(zone.ceilingM()).isEqualTo(300.0);
			assertThat(zone.altitudeRef()).isEqualTo(AltitudeReference.MSL);
			assertThat(zone.geometry().coordinates().getFirst()).hasSize(5);
		});
	}

	// --- The tracks ----------------------------------------------------------------------

	@Test
	void aTrackHoldsTheNewestRowOfEachBucketAndKeepsTheGap() {
		ReplayTrackDto track = service.track(operationId, FROM, at(60), 2.0);

		ReplayDroneTrackDto d1 = drone(track, D1);
		// 2 Hz: buckets of 500 ms from the start; the newest of five 10 Hz rows is at 400 ms into each bucket.
		assertThat(d1.t()).hasSize(100).startsWith(400L, 900L, 1400L);
		assertThat(d1.t()).noneMatch(t -> t >= 20_000 && t < 30_000);
		assertThat(d1.t()).contains(19_900L, 30_400L);
		// roll = (row % 100) / 2: row 4 has 2.0, row 9 has 4.5.
		assertThat(d1.roll()).startsWith(2.0, 4.5);
		assertThat(d1.pitch()).containsOnly(-2.0);
		assertThat(d1.vn()).containsOnly(0.5);
		assertThat(d1.missionSeq()).startsWith(0, 0);
		assertThat(track.modes()).containsExactly("AUTO");
		assertThat(d1.mode()).containsOnly(0);
		assertThat(d1.lat()).containsOnly(38.61);
	}

	@Test
	void consecutiveWindowsGiveTheSameBuckets() {
		ReplayDroneTrackDto whole = drone(service.track(operationId, FROM, at(60), 2.0), D3);
		ReplayDroneTrackDto first = drone(service.track(operationId, FROM, at(30), 2.0), D3);
		ReplayDroneTrackDto second = drone(service.track(operationId, at(30), at(60), 2.0), D3);

		List<Long> joined = new ArrayList<>(first.t());
		second.t().forEach(t -> joined.add(t + 30_000));
		assertThat(joined).isEqualTo(whole.t());
	}

	@Test
	void aTrackHoldsADroneOnlyWhileItWasInTheOperation() {
		ReplayTrackDto track = service.track(operationId, null, null, 1.0);

		assertThat(track.from()).isEqualTo(FROM);
		assertThat(track.to()).isEqualTo(TO);
		assertThat(drone(track, D2).t().getFirst()).isGreaterThanOrEqualTo(30_000L);
		assertThat(drone(track, D3).t().getLast()).isLessThanOrEqualTo(90_000L);
		assertThat(drone(track, D1).t().getLast()).isLessThan(120_000L);
		assertThat(track.modes()).containsExactly("AUTO", "RTL");
	}

	// --- Over HTTP -----------------------------------------------------------------------

	@Test
	void theEndpointsAnswerAndExplainTheirErrorsInTurkish() throws Exception {
		mvc.perform(get("/api/operations/{id}/replay", operationId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.drones.length()").value(3))
				.andExpect(jsonPath("$.markers[1].type").value("ALARM_RAISED"));
		mvc.perform(get("/api/operations/{id}/replay/track", operationId).param("from", FROM.toString())
						.param("to", at(10).toString()).param("hz", "2"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hz").value(2.0))
				.andExpect(jsonPath("$.drones[0].t.length()").value(20));

		mvc.perform(get("/api/operations/{id}/replay/track", operationId).param("hz", "3"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
				.andExpect(jsonPath("$.detail").value("hz 3 Hz olamaz; izin verilenler: 0,2 Hz, 1 Hz, 2 Hz, 10 Hz"));
		mvc.perform(get("/api/operations/{id}/replay/track", operationId).param("from", at(30).toString())
						.param("to", at(10).toString()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value("from, to'dan önce olmalı"));
		mvc.perform(get("/api/operations/{id}/replay", Long.MAX_VALUE))
				.andExpect(status().isNotFound());

		long planned = operation("Planlı", "PLANNED", null, null);
		mvc.perform(get("/api/operations/{id}/replay", planned))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(planned
						+ " numaralı operasyon henüz başlatılmadı; tekrar edilecek uçuş yok"));
	}

	// --- V14 through the telemetry listener ---------------------------------------------

	@Test
	void theListenerStoresTheReplayFields() {
		TelemetryListener listener = new TelemetryListener(jsonMapper, telemetryService, telemetryStats,
				mock(RabbitTemplate.class), droneMissionService);
		UUID session = UUID.randomUUID();
		Instant now = Instant.now();

		listener.onBatch(List.of(
				message(Map.ofEntries(Map.entry("schemaVersion", 2), Map.entry("sessionId", session.toString()),
						Map.entry("droneId", LISTENED), Map.entry("seq", 1), Map.entry("timestamp", now.toString()),
						Map.entry("position", Map.of("lat", 38.61, "lon", 39.28, "altMsl", 1210.0, "altRel", 120.0, "heading", 90.0)),
						Map.entry("velocity", Map.of("groundSpeed", 22.0, "vn", 0.7, "ve", 21.9, "vd", -0.4)),
						Map.entry("status", Map.of("mode", "AUTO", "armed", true, "missionSeq", 4, "rtlAltitudeM", 130.0)),
						Map.entry("home", Map.of("lat", 38.6125, "lon", 39.285, "altMsl", 1100.0)),
						// A right turn: right wing down.
						Map.entry("attitude", Map.of("roll", 25.0, "pitch", -2.5)),
						Map.entry("terrain", Map.of("terrainHeight", 1090.0, "agl", 120.0, "terrainStatus", "OK")),
						Map.entry("simFaults", Map.of("rtlAltitudeM", 20.0)))),
				// An older adapter: no attitude, no NED velocity, no home.
				message(Map.of("schemaVersion", 2, "sessionId", session.toString(), "droneId", LISTENED, "seq", 2,
						"timestamp", now.plusMillis(100).toString(),
						"position", Map.of("lat", 38.61, "lon", 39.28),
						"status", Map.of("mode", "AUTO", "armed", true)))));

		Map<String, Object> full = jdbc.queryForMap("SELECT * FROM telemetry WHERE drone_id = ? AND seq = 1", LISTENED);
		assertThat(full).containsEntry("roll", 25.0).containsEntry("pitch", -2.5)
				.containsEntry("vn", 0.7).containsEntry("ve", 21.9).containsEntry("vd", -0.4)
				.containsEntry("home_lat", 38.6125).containsEntry("home_lon", 39.285).containsEntry("home_alt_msl", 1100.0)
				.containsEntry("terrain_height", 1090.0).containsEntry("mission_seq", 4)
				.containsEntry("rtl_altitude_m", 130.0);

		Map<String, Object> old = jdbc.queryForMap("SELECT * FROM telemetry WHERE drone_id = ? AND seq = 2", LISTENED);
		assertThat(old).containsEntry("roll", null).containsEntry("pitch", null).containsEntry("vn", null)
				.containsEntry("home_lat", null).containsEntry("mission_seq", null).containsEntry("rtl_altitude_m", null);
	}

	// --- Helpers -------------------------------------------------------------------------

	private Message message(Map<String, Object> body) {
		MessageProperties properties = new MessageProperties();
		properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
		return new Message(jsonMapper.writeValueAsString(body).getBytes(StandardCharsets.UTF_8), properties);
	}

	private static ReplayDroneTrackDto drone(ReplayTrackDto track, int droneId) {
		return track.drones().stream().filter(d -> d.droneId() == droneId).findFirst().orElseThrow();
	}

	private long operation(String name, String status, Instant startedAt, Instant endedAt) {
		long id = jdbc.queryForObject("INSERT INTO operation (name, status, started_at, ended_at) VALUES (?, ?, ?, ?) "
				+ "RETURNING id", Long.class, name, status, startedAt == null ? null : Timestamp.from(startedAt),
				endedAt == null ? null : Timestamp.from(endedAt));
		operations.add(id);
		return id;
	}

	/** Seconds from the start; null: never. */
	private long zone(String name, double created, Double deleted, Double validFrom, Double validUntil) {
		long id = jdbc.queryForObject("""
				INSERT INTO geofence (id, name, area, active, kind, source, created_at, deleted_at, valid_from, valid_until)
				VALUES (nextval('geofence_id_seq'), ?, ST_GeogFromText(
				        'SRID=4326;POLYGON((39.28 38.60, 39.29 38.60, 39.29 38.61, 39.28 38.61, 39.28 38.60))'),
				        true, 'TEMPORARY', 'OPERATOR', ?, ?, ?, ?)
				RETURNING id
				""", Long.class, name, ts(created), deleted == null ? null : ts(deleted),
				validFrom == null ? null : ts(validFrom), validUntil == null ? null : ts(validUntil));
		zoneIds.add(id);
		return id;
	}

	private void member(long operation, int droneId, double seconds) {
		jdbc.update("INSERT INTO operation_drone (operation_id, drone_id, joined_at) VALUES (?, ?, ?)", operation,
				droneId, ts(seconds));
	}

	private void event(double seconds, String type, Integer droneId, String refId, String summary) {
		jdbc.update("INSERT INTO operation_event (operation_id, at, type, drone_id, ref_id, summary) "
				+ "VALUES (?, ?, ?, ?, ?, ?)", operationId, ts(seconds), type, droneId, refId, summary);
	}

	private void command(UUID id, int droneId, CommandType type, double seconds, String params) {
		jdbc.update("INSERT INTO command (id, drone_id, type, params, status, issued_at, completed_at) "
				+ "VALUES (?, ?, ?, CAST(? AS jsonb), 'ACCEPTED', ?, ?)", id, droneId, type.name(), params,
				ts(seconds - 0.5), ts(seconds));
	}

	/**
	 * Rows first..last at 10 Hz (row i at i x 100 ms), leaving out gapFirst..gapLast. Mode AUTO up to row 999,
	 * RTL after; roll (i % 100) / 2; the home moves at row 800.
	 */
	private void telemetry(int droneId, int first, int last, int gapFirst, int gapLast) {
		jdbc.update("""
				INSERT INTO telemetry (id, drone_id, session_id, seq, ts, received_at, late, position, alt_msl, alt_rel,
				                       heading, ground_speed, mode, armed, battery_percent, vn, ve, vd, roll, pitch,
				                       home_lat, home_lon, home_alt_msl, mission_seq)
				SELECT nextval('telemetry_id_seq'), ?, ?, i, CAST(? AS timestamptz) + i * interval '100 milliseconds',
				       CAST(? AS timestamptz) + i * interval '100 milliseconds', false,
				       ST_SetSRID(ST_MakePoint(39.28, 38.61), 4326)::geography, 1210, 100, 90, 22,
				       CASE WHEN i < 1000 THEN 'AUTO' ELSE 'RTL' END, true, 80, 0.5, 21.9, -0.4, (i % 100) / 2.0, -2.0,
				       CASE WHEN i < 800 THEN 38.6125 ELSE 38.62 END, 39.285, 1100, i / 600
				FROM generate_series(?, ?) AS i
				WHERE NOT (i BETWEEN ? AND ?)
				""", droneId, UUID.randomUUID(), Timestamp.from(FROM), Timestamp.from(FROM), first, last, gapFirst,
				gapLast);
	}

	private static Timestamp ts(double seconds) {
		return Timestamp.from(at(seconds));
	}

	private static Instant at(double seconds) {
		return FROM.plusMillis(Math.round(seconds * 1000));
	}

	private static ReplayIntervalDto interval(double from, double to) {
		return new ReplayIntervalDto(at(from), at(to));
	}

}
