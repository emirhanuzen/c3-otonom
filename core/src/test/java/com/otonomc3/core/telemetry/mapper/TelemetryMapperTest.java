package com.otonomc3.core.telemetry.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import com.otonomc3.core.telemetry.dto.TelemetryHistoryItemDto;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import com.otonomc3.core.telemetry.persistence.TelemetryEntity;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;

/**
 * TelemetryMapper gives exactly what TelemetryService.toRecord and TelemetryHistoryItemDto.from gave
 * before the move to MapStruct.
 */
class TelemetryMapperTest {

	private static final Instant T0 = Instant.parse("2026-11-08T12:00:00Z");
	private static final UUID SESSION = UUID.fromString("0f4c2b1e-6a7d-4e1f-8a2b-3c4d5e6f7a8b");
	private static final GeometryFactory WGS84 = new GeometryFactory(new PrecisionModel(), 4326);

	private final TelemetryMapper mapper = new TelemetryMapperImpl();

	// --- message -> entity -----------------------------------------------------------

	@Test
	void fullMessageGivesTheSameRowAsBefore() {
		TelemetryMessageDto message = message(new TelemetryMessageDto.Position(38.61, 39.28, 1210.0, 120.0, 90.0),
				new TelemetryMessageDto.Velocity(22.0, 23.5, 0.4), new TelemetryMessageDto.Battery(64, 15.8),
				new TelemetryMessageDto.Gps(3, 14), new TelemetryMessageDto.Status("AUTO", true));

		TelemetryEntity entity = mapper.toEntity(message, T0.plusMillis(300), true);

		assertSameRow(entity, legacyToRecord(message, T0.plusMillis(300), true));
		assertThat(entity.getPosition().getSRID()).isEqualTo(4326);
		assertThat(entity.getPosition().getX()).isEqualTo(39.28);
		assertThat(entity.getPosition().getY()).isEqualTo(38.61);
	}

	@Test
	void messageWithoutGroupsGivesTheSameRowAsBefore() {
		TelemetryMessageDto message = message(null, null, null, null, null);

		TelemetryEntity entity = mapper.toEntity(message, T0, false);

		assertSameRow(entity, legacyToRecord(message, T0, false));
		assertThat(entity.getPosition()).isNull();
		assertThat(entity.getMode()).isNull();
	}

	@Test
	void positionWithoutLongitudeKeepsTheAltitudesButNoPoint() {
		TelemetryMessageDto message = message(new TelemetryMessageDto.Position(38.61, null, 1210.0, 120.0, null),
				null, new TelemetryMessageDto.Battery(null, 15.8), null, new TelemetryMessageDto.Status(null, false));

		TelemetryEntity entity = mapper.toEntity(message, T0, false);

		assertSameRow(entity, legacyToRecord(message, T0, false));
		assertThat(entity.getPosition()).isNull();
		assertThat(entity.getAltMsl()).isEqualTo(1210.0);
	}

	// --- V14: the replay's fields ------------------------------------------------------

	@Test
	void theReplayFieldsAreStoredWithTheirSigns() {
		TelemetryMessageDto message = new TelemetryMessageDto(TelemetryMessageDto.SCHEMA_VERSION, SESSION, 3, 42L, T0,
				new TelemetryMessageDto.Position(38.61, 39.28, 1210.0, 120.0, 90.0),
				new TelemetryMessageDto.Velocity(22.0, 23.5, 0.4, 0.7, 21.9, -0.4),
				new TelemetryMessageDto.Battery(64, 15.8), new TelemetryMessageDto.Gps(3, 14),
				new TelemetryMessageDto.Status("AUTO", true, false, 0, 4),
				new TelemetryMessageDto.Home(38.6125, 39.285, 1100.0),
				// A right turn: right wing down (positive roll), nose a little down.
				new TelemetryMessageDto.Attitude(25.0, -2.5),
				new TelemetryMessageDto.Terrain(1090.0, 120.0, TelemetryMessageDto.TERRAIN_OK),
				new TelemetryMessageDto.Navigation(3.0, 400.0),
				new TelemetryMessageDto.SimFaults(false, 1.0, false, 0.0, false, false, 130.0, false));

		TelemetryEntity entity = mapper.toEntity(message, T0, false);

		assertThat(entity.getVn()).isEqualTo(0.7);
		assertThat(entity.getVe()).isEqualTo(21.9);
		assertThat(entity.getVd()).isEqualTo(-0.4);
		assertThat(entity.getRoll()).isEqualTo(25.0);
		assertThat(entity.getPitch()).isEqualTo(-2.5);
		assertThat(entity.getHomeLat()).isEqualTo(38.6125);
		assertThat(entity.getHomeLon()).isEqualTo(39.285);
		assertThat(entity.getHomeAltMsl()).isEqualTo(1100.0);
		assertThat(entity.getTerrainHeight()).isEqualTo(1090.0);
		assertThat(entity.getMissionSeq()).isEqualTo(4);
		// From an adapter without status.rtlAltitudeM: the simulator's value.
		assertThat(entity.getRtlAltitudeM()).isEqualTo(130.0);
	}

	@Test
	void theRtlAltitudeOfTheStatusIsStoredWithoutASimulator() {
		assertThat(rtlAltitude(150.0, null)).isEqualTo(150.0);
		assertThat(rtlAltitude(150.0, 130.0)).isEqualTo(150.0);
		// -1: the drone keeps its altitude, so there is none to show.
		assertThat(rtlAltitude(null, -1.0)).isNull();
		assertThat(rtlAltitude(null, null)).isNull();
	}

	private Double rtlAltitude(Double status, Double simFaults) {
		return mapper.toEntity(new TelemetryMessageDto(TelemetryMessageDto.SCHEMA_VERSION, SESSION, 3, 42L, T0, null,
				null, null, null, new TelemetryMessageDto.Status("AUTO", true, null, null, null, status), null, null, null,
				null, simFaults == null ? null
						: new TelemetryMessageDto.SimFaults(null, null, null, null, null, null, simFaults)), T0, false)
				.getRtlAltitudeM();
	}

	@Test
	void anOlderMessageLeavesTheReplayFieldsNull() {
		// Schema v2 without velocity.vn/ve/vd, attitude, home, terrain, mission item or sim faults.
		TelemetryEntity entity = mapper.toEntity(message(new TelemetryMessageDto.Position(38.61, 39.28, 1210.0, 120.0,
				90.0), new TelemetryMessageDto.Velocity(22.0, 23.5, 0.4), null, null,
				new TelemetryMessageDto.Status("AUTO", true)), T0, false);

		assertThat(entity).extracting(TelemetryEntity::getVn, TelemetryEntity::getVe, TelemetryEntity::getVd,
				TelemetryEntity::getRoll, TelemetryEntity::getPitch, TelemetryEntity::getHomeLat,
				TelemetryEntity::getHomeLon, TelemetryEntity::getHomeAltMsl, TelemetryEntity::getTerrainHeight,
				TelemetryEntity::getMissionSeq, TelemetryEntity::getRtlAltitudeM)
				.containsOnlyNulls();
	}

	@Test
	void anUnknownGroundIsNotStoredAsTheTerrainHeight() {
		TelemetryMessageDto message = new TelemetryMessageDto(TelemetryMessageDto.SCHEMA_VERSION, SESSION, 3, 42L, T0,
				null, null, null, null, null, null, null,
				new TelemetryMessageDto.Terrain(1090.0, 120.0, "PENDING"), null);

		assertThat(mapper.toEntity(message, T0, false).getTerrainHeight()).isNull();
	}

	// --- entity -> history item --------------------------------------------------------

	@Test
	void storedRowWithPositionEqualsTheOldHistoryItem() {
		TelemetryEntity entity = mapper.toEntity(message(new TelemetryMessageDto.Position(38.61, 39.28, 1210.0,
				120.0, 90.0), new TelemetryMessageDto.Velocity(22.0, 23.5, 0.4), new TelemetryMessageDto.Battery(64,
				15.8), new TelemetryMessageDto.Gps(3, 14), new TelemetryMessageDto.Status("AUTO", true)), T0, true);
		entity.setId(99L);

		TelemetryHistoryItemDto item = mapper.toHistoryItem(entity);

		assertThat(item).isEqualTo(legacyFrom(entity));
		assertThat(item.lat()).isEqualTo(38.61);
		assertThat(item.lon()).isEqualTo(39.28);
	}

	@Test
	void storedRowWithoutOrWithEmptyPositionEqualsTheOldHistoryItem() {
		TelemetryEntity entity = mapper.toEntity(message(null, null, null, null, null), T0, false);
		assertThat(mapper.toHistoryItem(entity)).isEqualTo(legacyFrom(entity));
		assertThat(mapper.toHistoryItem(entity).lat()).isNull();

		entity.setPosition(WGS84.createPoint());
		assertThat(mapper.toHistoryItem(entity)).isEqualTo(legacyFrom(entity));
		assertThat(mapper.toHistoryItem(entity).lon()).isNull();
	}

	private static TelemetryMessageDto message(TelemetryMessageDto.Position position,
			TelemetryMessageDto.Velocity velocity, TelemetryMessageDto.Battery battery, TelemetryMessageDto.Gps gps,
			TelemetryMessageDto.Status status) {
		return new TelemetryMessageDto(TelemetryMessageDto.SCHEMA_VERSION, SESSION, 3, 42L, T0, position, velocity,
				battery, gps, status, null, null, null, null);
	}

	/** Field by field; the point by its exact coordinates and SRID. */
	private static void assertSameRow(TelemetryEntity actual, TelemetryEntity expected) {
		assertThat(actual).usingRecursiveComparison().ignoringFields("position").isEqualTo(expected);
		if (expected.getPosition() == null) {
			assertThat(actual.getPosition()).isNull();
		} else {
			assertThat(actual.getPosition().equalsExact(expected.getPosition())).isTrue();
			assertThat(actual.getPosition().getSRID()).isEqualTo(expected.getPosition().getSRID());
		}
	}

	/** The body of the removed TelemetryService.toRecord, with isLate's result passed in, kept as the reference. */
	private static TelemetryEntity legacyToRecord(TelemetryMessageDto message, Instant receivedAt, boolean late) {
		TelemetryEntity record = new TelemetryEntity();
		record.setDroneId(message.droneId());
		record.setSessionId(message.sessionId());
		record.setSeq(message.seq());
		record.setTimestamp(message.timestamp());
		record.setReceivedAt(receivedAt);
		record.setLate(late);

		TelemetryMessageDto.Position position = message.position();
		if (position != null) {
			record.setPosition(legacyToPoint(position.lat(), position.lon()));
			record.setAltMsl(position.altMsl());
			record.setAltRel(position.altRel());
			record.setHeading(position.heading());
		}
		TelemetryMessageDto.Velocity velocity = message.velocity();
		if (velocity != null) {
			record.setGroundSpeed(velocity.groundSpeed());
			record.setAirSpeed(velocity.airSpeed());
			record.setClimbRate(velocity.climbRate());
		}
		TelemetryMessageDto.Battery battery = message.battery();
		if (battery != null) {
			record.setBatteryPercent(battery.percent());
			record.setBatteryVoltage(battery.voltage());
		}
		TelemetryMessageDto.Gps gps = message.gps();
		if (gps != null) {
			record.setGpsFixType(gps.fixType());
			record.setGpsSatellites(gps.satellites());
		}
		TelemetryMessageDto.Status status = message.status();
		if (status != null) {
			record.setMode(status.mode());
			record.setArmed(status.armed());
		}
		return record;
	}

	private static Point legacyToPoint(Double lat, Double lon) {
		if (lat == null || lon == null) {
			return null;
		}
		return WGS84.createPoint(new Coordinate(lon, lat));
	}

	/** The body of the removed TelemetryHistoryItemDto.from, kept as the reference. */
	private static TelemetryHistoryItemDto legacyFrom(TelemetryEntity entity) {
		Point position = entity.getPosition();
		Double lat = position == null || position.isEmpty() ? null : position.getY();
		Double lon = position == null || position.isEmpty() ? null : position.getX();
		return new TelemetryHistoryItemDto(
				entity.getSessionId(),
				entity.getSeq(),
				entity.getTimestamp(),
				entity.getReceivedAt(),
				entity.isLate(),
				lat,
				lon,
				entity.getAltMsl(),
				entity.getAltRel(),
				entity.getHeading(),
				entity.getGroundSpeed(),
				entity.getAirSpeed(),
				entity.getClimbRate(),
				entity.getBatteryPercent(),
				entity.getBatteryVoltage(),
				entity.getGpsFixType(),
				entity.getGpsSatellites(),
				entity.getMode(),
				entity.getArmed());
	}

}
