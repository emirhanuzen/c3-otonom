package com.otonomc3.core.report.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.operation.service.OperationEventSeverity;
import com.otonomc3.core.report.dto.ReportDto;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ReportRepository {

	private final NamedParameterJdbcTemplate jdbc;

	public ReportRepository(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** One drone's flight within one interval it was in the operation. */
	public record Flight(double distanceM, Double maxAltRelM, Double maxAltMslM, Integer firstBattery,
			Integer lastBattery, long samples) {
	}

	public record CommandRow(UUID id, int droneId, CommandType type, CommandStatus status, String detail,
			Instant issuedAt, String issuedBy) {
	}

	/**
	 * Of the telemetry with from <= ts < to: the path over 1 Hz samples (as the replay samples them) without the
	 * steps over gaps longer than 10 s or between two disarmed samples, the highest altitudes and the first and
	 * last known battery.
	 */
	public Flight flight(int droneId, Instant from, Instant to) {
		return jdbc.queryForObject("""
				WITH raw AS (
				    SELECT ts, position, alt_rel, alt_msl, battery_percent, armed
				    FROM telemetry WHERE drone_id = :droneId AND ts >= :from AND ts < :to
				), sampled AS (
				    SELECT DISTINCT ON (bucket) ts, position, armed
				    FROM (SELECT date_bin(INTERVAL '1 second', ts, :from) AS bucket, * FROM raw) b
				    WHERE position IS NOT NULL
				    ORDER BY bucket, ts DESC
				), steps AS (
				    SELECT ts, position, armed, lag(ts) OVER w AS prev_ts, lag(position) OVER w AS prev_position,
				           lag(armed) OVER w AS prev_armed
				    FROM sampled WINDOW w AS (ORDER BY ts)
				)
				SELECT COALESCE((SELECT SUM(ST_Distance(position, prev_position)) FROM steps
				                 WHERE ts - prev_ts <= INTERVAL '10 seconds'
				                   AND (armed IS DISTINCT FROM FALSE OR prev_armed IS DISTINCT FROM FALSE)), 0) AS distance,
				       MAX(alt_rel) AS max_rel, MAX(alt_msl) AS max_msl,
				       (array_agg(battery_percent ORDER BY ts) FILTER (WHERE battery_percent IS NOT NULL))[1] AS first_battery,
				       (array_agg(battery_percent ORDER BY ts DESC) FILTER (WHERE battery_percent IS NOT NULL))[1] AS last_battery,
				       COUNT(*) AS samples
				FROM raw
				""", new MapSqlParameterSource("droneId", droneId).addValue("from", timestamp(from))
				.addValue("to", timestamp(to)),
				(rs, i) -> new Flight(rs.getDouble("distance"), rs.getObject("max_rel", Double.class),
						rs.getObject("max_msl", Double.class), integer(rs, "first_battery"),
						integer(rs, "last_battery"), rs.getLong("samples")));
	}

	public List<ReportDto.AlarmCount> alarms(long operationId) {
		return jdbc.query("""
				SELECT type, severity, COUNT(*) AS n FROM alarm
				WHERE id IN (SELECT CAST(ref_id AS bigint) FROM operation_event
				             WHERE operation_id = :id AND type = 'ALARM' AND ref_id IS NOT NULL)
				GROUP BY type, severity
				ORDER BY severity, type
				""", new MapSqlParameterSource("id", operationId),
				(rs, i) -> new ReportDto.AlarmCount(AlarmType.valueOf(rs.getString("type")),
						AlarmSeverity.valueOf(rs.getString("severity")), rs.getLong("n")));
	}

	public List<CommandRow> commands(long operationId) {
		return jdbc.query("""
				SELECT c.id, c.drone_id, c.type, c.status, c.detail, c.issued_at, c.issued_by FROM command c
				WHERE CAST(c.id AS text) IN (SELECT ref_id FROM operation_event
				                             WHERE operation_id = :id AND type = 'COMMAND')
				ORDER BY c.issued_at, c.drone_id
				""", new MapSqlParameterSource("id", operationId),
				(rs, i) -> new CommandRow(rs.getObject("id", UUID.class), rs.getInt("drone_id"),
						CommandType.valueOf(rs.getString("type")), CommandStatus.valueOf(rs.getString("status")),
						rs.getString("detail"), instant(rs, "issued_at"), rs.getString("issued_by")));
	}

	public List<ReportDto.Entry> timeline(long operationId) {
		return jdbc.query("""
				SELECT at, severity, summary, actor FROM operation_event
				WHERE operation_id = :id AND type IN ('STATUS_CHANGED', 'NOTE', 'DRONE_JOINED', 'DRONE_LEFT')
				ORDER BY at, id
				""", new MapSqlParameterSource("id", operationId),
				(rs, i) -> new ReportDto.Entry(instant(rs, "at"),
						OperationEventSeverity.valueOf(rs.getString("severity")), rs.getString("summary"),
						rs.getString("actor")));
	}

	private static OffsetDateTime timestamp(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		return rs.getObject(column, OffsetDateTime.class).toInstant();
	}

	private static Integer integer(ResultSet rs, String column) throws SQLException {
		int value = rs.getInt(column);
		return rs.wasNull() ? null : value;
	}

}
