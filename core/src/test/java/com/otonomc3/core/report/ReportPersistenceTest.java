package com.otonomc3.core.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.report.dto.ReportDto;
import com.otonomc3.core.report.service.ReportNotAvailableException;
import com.otonomc3.core.report.service.ReportService;
import com.otonomc3.core.testsupport.LoggedInUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The report's numbers against the real PostGIS database. A completed operation of 120 s with drone 9701, which
 * flies north at 1 Hz for 0.0001 degrees (about 11.1 m) a second, climbing 1 m a second and losing 1 % every 10 s,
 * with a telemetry gap from 60 to 80 s; drone 9702 has no telemetry at all. Paused from 40 to 50.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(LoggedInUser.class)
class ReportPersistenceTest {

	private static final int D1 = 9701;
	private static final int D2 = 9702;
	private static final long ALARM = 990_000_701L;
	private static final Instant FROM = Instant.parse("2026-10-15T09:00:00Z");

	@Autowired
	private ReportService service;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private MockMvc mvc;

	private long operation;
	private final UUID command = UUID.randomUUID();

	@BeforeEach
	void setUp() {
		operation = jdbc.queryForObject("""
				INSERT INTO operation (name, objective, status, started_at, ended_at, approved_by, approved_at)
				VALUES ('Rapor testi', 'Deneme', 'COMPLETED', ?, ?, 'Ayşe', ?) RETURNING id
				""", Long.class, ts(0), ts(120), ts(-60));
		for (int drone : new int[] { D1, D2 }) {
			jdbc.update("INSERT INTO operation_drone (operation_id, drone_id, joined_at) VALUES (?, ?, ?)", operation,
					drone, ts(-100));
		}
		jdbc.update("""
				INSERT INTO telemetry (id, drone_id, session_id, seq, ts, received_at, late, position, alt_msl, alt_rel,
				                       armed, battery_percent)
				SELECT nextval('telemetry_id_seq'), ?, ?, i, CAST(? AS timestamptz) + i * interval '1 second',
				       CAST(? AS timestamptz) + i * interval '1 second', false,
				       ST_SetSRID(ST_MakePoint(39.3, 38.6 + i * 0.0001), 4326)::geography, 1000 + i, i, true,
				       90 - i / 10
				FROM generate_series(0, 120) AS i WHERE i <= 60 OR i >= 80
				""", D1, UUID.randomUUID(), ts(0), ts(0));
		jdbc.update("INSERT INTO alarm (id, drone_id, type, severity, message, raised_at, updated_at, cleared_at) "
				+ "VALUES (?, ?, 'LOW_BATTERY', 'CRITICAL', 'Batarya', ?, ?, ?)", ALARM, D1, ts(20), ts(25), ts(35));
		event(20, "ALARM", D1, Long.toString(ALARM), "IHA-9701: Uyarı: Batarya");
		event(25, "ALARM", D1, Long.toString(ALARM), "IHA-9701: Alarm kritik seviyeye yükseldi: Batarya");
		event(0, "STATUS_CHANGED", null, null, "Operasyon başlatıldı");
		event(40, "STATUS_CHANGED", null, null, "Operasyon duraklatıldı");
		event(50, "STATUS_CHANGED", null, null, "Operasyon devam ettirildi");
		event(120, "STATUS_CHANGED", null, null, "Operasyon tamamlandı");
		jdbc.update("INSERT INTO command (id, drone_id, type, params, status, detail, issued_at) "
				+ "VALUES (?, ?, 'LOITER', CAST('{}' AS jsonb), 'ACCEPTED', NULL, ?)", command, D1, ts(40));
		event(40, "COMMAND", D1, command.toString(), "IHA-9701: Bekle komutu verildi");
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("DELETE FROM operation WHERE id = ?", operation);
		jdbc.update("DELETE FROM telemetry WHERE drone_id IN (?, ?)", D1, D2);
		jdbc.update("DELETE FROM command WHERE drone_id IN (?, ?)", D1, D2);
		jdbc.update("DELETE FROM alarm WHERE id BETWEEN ? AND ?", ALARM, ALARM + 3);
	}

	@Test
	void theNumbersComeFromTheRecordedFlight() {
		ReportDto report = service.report(operation);

		assertThat(report.durationSeconds()).isEqualTo(120);
		assertThat(report.pausedSeconds()).isEqualTo(10);
		assertThat(report.approval().approvedBy()).isEqualTo("Ayşe");

		ReportDto.Drone flown = report.drones().getFirst();
		// 60 steps before the gap and 40 after it, each 0.0001 degrees of latitude; the gap's 20 are left out.
		assertThat(flown.distanceM()).isCloseTo(100 * 11.1, within(3.0));
		assertThat(flown.maxAltRelM()).isEqualTo(120.0);
		assertThat(flown.maxAltMslM()).isEqualTo(1120.0);
		assertThat(flown.batteryStartPercent()).isEqualTo(90);
		assertThat(flown.batteryEndPercent()).isEqualTo(78);
		assertThat(flown.batteryUsedPercent()).isEqualTo(12);

		assertThat(report.drones().get(1)).isEqualTo(new ReportDto.Drone(D2, null, null, null, null, null, null));
		assertThat(report.alarms()).containsExactly(
				new ReportDto.AlarmCount(AlarmType.LOW_BATTERY, AlarmSeverity.CRITICAL, 1));
		assertThat(report.commands()).singleElement()
				.satisfies(c -> assertThat(c.droneId()).isEqualTo(D1));
		assertThat(report.timeline()).extracting(ReportDto.Entry::summary).containsExactly("Operasyon başlatıldı",
				"Operasyon duraklatıldı", "Operasyon devam ettirildi", "Operasyon tamamlandı");
	}

	/**
	 * The SITL flight of 2026-12-27: every collision alarm had been CRITICAL and fell back to WARNING before it
	 * cleared, and the report called them all warnings.
	 */
	@Test
	void anAlarmCountsWithTheHighestSeverityItHadNotTheLast() {
		pairAlarm(ALARM + 1, "Çarpışma riski oluştu (kritik)", null);
		pairAlarm(ALARM + 2, "Çarpışma riski oluştu", "Çarpışma riski kritik");
		pairAlarm(ALARM + 3, "Çarpışma riski oluştu", null);
		jdbc.update("UPDATE alarm SET severity = 'WARNING' WHERE id = ?", ALARM);

		assertThat(service.report(operation).alarms()).containsExactly(
				new ReportDto.AlarmCount(AlarmType.COLLISION_RISK, AlarmSeverity.CRITICAL, 2),
				new ReportDto.AlarmCount(AlarmType.LOW_BATTERY, AlarmSeverity.CRITICAL, 1),
				new ReportDto.AlarmCount(AlarmType.COLLISION_RISK, AlarmSeverity.WARNING, 1));
	}

	@Test
	void onlyAnEndedOperationHasAReport() throws Exception {
		mvc.perform(get("/api/operations/" + operation + "/report")).andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("Rapor testi"));

		jdbc.update("UPDATE operation SET status = 'PAUSED', ended_at = NULL WHERE id = ?", operation);
		assertThatThrownBy(() -> service.report(operation)).isInstanceOf(ReportNotAvailableException.class);
		mvc.perform(get("/api/operations/" + operation + "/report")).andExpect(status().isConflict());
	}

	/** A cleared alarm of the pair whose stored (last) severity is WARNING. */
	private void pairAlarm(long id, String raised, String escalated) {
		jdbc.update("INSERT INTO alarm (id, drone_id, peer_drone_id, type, severity, message, raised_at, updated_at, "
				+ "cleared_at) VALUES (?, ?, ?, 'COLLISION_RISK', 'WARNING', 'Yakın', ?, ?, ?)", id, D1, D2, ts(5),
				ts(12), ts(15));
		event(5, "ALARM", D1, Long.toString(id), "IHA-9701 ↔ IHA-9702: " + raised + ": Yakın");
		if (escalated != null) {
			event(8, "ALARM", D1, Long.toString(id), "IHA-9701 ↔ IHA-9702: " + escalated + ": Yakın");
		}
		event(15, "ALARM", D1, Long.toString(id), "IHA-9701 ↔ IHA-9702: Alarm kapandı (en yakın 18 m / 7 m): Yakın");
	}

	private void event(int seconds, String type, Integer drone, String ref, String summary) {
		jdbc.update("INSERT INTO operation_event (operation_id, at, type, drone_id, ref_id, summary) "
				+ "VALUES (?, ?, ?, ?, ?, ?)", operation, ts(seconds), type, drone, ref, summary);
	}

	private static Timestamp ts(int seconds) {
		return Timestamp.from(FROM.plusSeconds(seconds));
	}

}
