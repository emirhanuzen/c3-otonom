package com.otonomc3.core.replay.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.operation.service.OperationEventType;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The reads of the flight replay, in plain SQL: the operation log, its drones, alarms and commands, and the
 * telemetry sampled in the database (one row per time bucket), so a long operation never travels in full.
 */
@Repository
public class ReplayRepository {

	/** At most this many home changes per drone and window; a home moves a few times per flight at most. */
	private static final int MAX_HOMES = 1000;

	private final NamedParameterJdbcTemplate jdbc;

	public ReplayRepository(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public record EventRow(Instant at, OperationEventType type, Integer droneId, String refId, String summary) {
	}

	public record MemberRow(int droneId, Instant joinedAt) {
	}

	public record AlarmRow(long id, int droneId, Integer peerDroneId, AlarmType type, AlarmSeverity severity) {
	}

	public record CommandRow(UUID id, int droneId, CommandType type, String params, Instant issuedAt,
			Instant completedAt) {

		/** When the command took effect: its result, or its issue when no result time was stored. */
		public Instant effectiveAt() {
			return completedAt != null ? completedAt : issuedAt;
		}

	}

	public record SampleRow(Instant ts, Double lat, Double lon, Double altMsl, Double altRel, Double heading,
			Double groundSpeed, Double vn, Double ve, Double vd, Double roll, Double pitch, String mode, Boolean armed,
			Integer battery, Integer missionSeq, boolean late) {
	}

	public record HomeRow(Instant ts, double lat, double lon, Double altMsl, Double rtlAltitudeM) {
	}

	/** The operation's log, oldest first. */
	public List<EventRow> events(long operationId) {
		return jdbc.query("""
				SELECT at, type, drone_id, ref_id, summary
				FROM operation_event
				WHERE operation_id = :operationId
				ORDER BY at, id
				""", new MapSqlParameterSource("operationId", operationId),
				(rs, i) -> new EventRow(instant(rs, "at"), OperationEventType.valueOf(rs.getString("type")),
						integer(rs, "drone_id"), rs.getString("ref_id"), rs.getString("summary")));
	}

	/** The drones in the operation now (a drone that was removed has no row any more; the log tells about it). */
	public List<MemberRow> members(long operationId) {
		return jdbc.query("""
				SELECT drone_id, joined_at FROM operation_drone WHERE operation_id = :operationId ORDER BY drone_id
				""", new MapSqlParameterSource("operationId", operationId),
				(rs, i) -> new MemberRow(rs.getInt("drone_id"), instant(rs, "joined_at")));
	}

	public List<AlarmRow> alarms(Collection<Long> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		return jdbc.query("""
				SELECT id, drone_id, peer_drone_id, type, severity FROM alarm WHERE id IN (:ids)
				""", new MapSqlParameterSource("ids", ids),
				(rs, i) -> new AlarmRow(rs.getLong("id"), rs.getInt("drone_id"), integer(rs, "peer_drone_id"),
						AlarmType.valueOf(rs.getString("type")), AlarmSeverity.valueOf(rs.getString("severity"))));
	}

	/** The drone's ACCEPTED commands of the given types issued at or before {@code to}, oldest first. */
	public List<CommandRow> acceptedCommands(int droneId, Collection<CommandType> types, Instant to) {
		return jdbc.query("""
				SELECT id, drone_id, type, params::text AS params, issued_at, completed_at
				FROM command
				WHERE drone_id = :droneId AND status = 'ACCEPTED' AND type IN (:types) AND issued_at <= :to
				ORDER BY issued_at, id
				""", new MapSqlParameterSource("droneId", droneId)
				.addValue("types", types.stream().map(Enum::name).toList())
				.addValue("to", timestamp(to)),
				(rs, i) -> new CommandRow(rs.getObject("id", UUID.class), rs.getInt("drone_id"),
						CommandType.valueOf(rs.getString("type")), rs.getString("params"), instant(rs, "issued_at"),
						instant(rs, "completed_at")));
	}

	/**
	 * The drone's telemetry with from <= ts < to, one row per bucket of {@code stepMillis} counted from
	 * {@code origin}: the newest row of each bucket, oldest bucket first. With the same origin, consecutive
	 * windows give the same buckets. Uses the (drone_id, ts) index.
	 */
	public List<SampleRow> samples(int droneId, Instant from, Instant to, Instant origin, long stepMillis) {
		return jdbc.query("""
				SELECT DISTINCT ON (bucket) ts, lat, lon, alt_msl, alt_rel, heading, ground_speed, vn, ve, vd, roll,
				       pitch, mode, armed, battery_percent, mission_seq, late
				FROM (
				    SELECT date_bin(CAST(:step AS interval), ts, :origin) AS bucket, ts,
				           ST_Y(position::geometry) AS lat, ST_X(position::geometry) AS lon, alt_msl, alt_rel, heading,
				           ground_speed, vn, ve, vd, roll, pitch, mode, armed, battery_percent, mission_seq, late
				    FROM telemetry
				    WHERE drone_id = :droneId AND ts >= :from AND ts < :to
				) t
				ORDER BY bucket, ts DESC
				""", new MapSqlParameterSource("droneId", droneId)
				.addValue("from", timestamp(from))
				.addValue("to", timestamp(to))
				.addValue("origin", timestamp(origin))
				.addValue("step", stepMillis + " milliseconds"),
				ReplayRepository::sample);
	}

	/** The drone's home and RTL altitude at the window's start and every change of them within from <= ts <= to. */
	public List<HomeRow> homes(int droneId, Instant from, Instant to) {
		return jdbc.query("""
				SELECT ts, home_lat, home_lon, home_alt_msl, rtl_altitude_m
				FROM (
				    SELECT ts, home_lat, home_lon, home_alt_msl, rtl_altitude_m,
				           lag(rtl_altitude_m) OVER w AS prev_rtl,
				           lag(home_lat) OVER w AS prev_lat, lag(home_lon) OVER w AS prev_lon,
				           lag(home_alt_msl) OVER w AS prev_alt, row_number() OVER w AS n
				    FROM telemetry
				    WHERE drone_id = :droneId AND ts >= :from AND ts <= :to
				      AND home_lat IS NOT NULL AND home_lon IS NOT NULL
				    WINDOW w AS (ORDER BY ts)
				) h
				WHERE n = 1 OR home_lat IS DISTINCT FROM prev_lat OR home_lon IS DISTINCT FROM prev_lon
				   OR home_alt_msl IS DISTINCT FROM prev_alt OR rtl_altitude_m IS DISTINCT FROM prev_rtl
				ORDER BY ts
				LIMIT :limit
				""", new MapSqlParameterSource("droneId", droneId)
				.addValue("from", timestamp(from))
				.addValue("to", timestamp(to))
				.addValue("limit", MAX_HOMES),
				(rs, i) -> new HomeRow(instant(rs, "ts"), rs.getDouble("home_lat"), rs.getDouble("home_lon"),
						doubleOrNull(rs, "home_alt_msl"), doubleOrNull(rs, "rtl_altitude_m")));
	}

	private static SampleRow sample(ResultSet rs, int i) throws SQLException {
		return new SampleRow(instant(rs, "ts"), doubleOrNull(rs, "lat"), doubleOrNull(rs, "lon"),
				doubleOrNull(rs, "alt_msl"), doubleOrNull(rs, "alt_rel"), doubleOrNull(rs, "heading"),
				doubleOrNull(rs, "ground_speed"), doubleOrNull(rs, "vn"), doubleOrNull(rs, "ve"),
				doubleOrNull(rs, "vd"), doubleOrNull(rs, "roll"), doubleOrNull(rs, "pitch"), rs.getString("mode"),
				rs.getObject("armed", Boolean.class), integer(rs, "battery_percent"), integer(rs, "mission_seq"),
				rs.getBoolean("late"));
	}

	private static OffsetDateTime timestamp(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static Integer integer(ResultSet rs, String column) throws SQLException {
		int value = rs.getInt(column);
		return rs.wasNull() ? null : value;
	}

	private static Double doubleOrNull(ResultSet rs, String column) throws SQLException {
		double value = rs.getDouble(column);
		return rs.wasNull() ? null : value;
	}

}
