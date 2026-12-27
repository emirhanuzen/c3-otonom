package com.otonomc3.core.telemetry.mapper;

import java.time.Instant;

import com.otonomc3.core.telemetry.dto.TelemetryHistoryItemDto;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import com.otonomc3.core.telemetry.persistence.TelemetryEntity;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

/**
 * A telemetry message to the row it is stored as (TelemetryEntity), and a stored row to an item of the
 * history API. The stored point has x = longitude, y = latitude, as PostGIS expects.
 */
@Mapper
public interface TelemetryMapper {

	GeometryFactory WGS84 = new GeometryFactory(new PrecisionModel(), 4326);

	@Mapping(target = "lat", source = "position", qualifiedByName = "latitude")
	@Mapping(target = "lon", source = "position", qualifiedByName = "longitude")
	TelemetryHistoryItemDto toHistoryItem(TelemetryEntity entity);

	/**
	 * A group of the message left out (e.g. no battery) leaves its columns null.
	 *
	 * @param late whether the message arrived late (TelemetryService decides)
	 */
	@Mapping(target = "id", ignore = true)
	@Mapping(target = "droneId", source = "message.droneId")
	@Mapping(target = "sessionId", source = "message.sessionId")
	@Mapping(target = "seq", source = "message.seq")
	@Mapping(target = "timestamp", source = "message.timestamp")
	@Mapping(target = "receivedAt", source = "receivedAt")
	@Mapping(target = "late", source = "late")
	@Mapping(target = "position", source = "message.position", qualifiedByName = "point")
	@Mapping(target = "altMsl", source = "message.position.altMsl")
	@Mapping(target = "altRel", source = "message.position.altRel")
	@Mapping(target = "heading", source = "message.position.heading")
	@Mapping(target = "groundSpeed", source = "message.velocity.groundSpeed")
	@Mapping(target = "airSpeed", source = "message.velocity.airSpeed")
	@Mapping(target = "climbRate", source = "message.velocity.climbRate")
	@Mapping(target = "batteryPercent", source = "message.battery.percent")
	@Mapping(target = "batteryVoltage", source = "message.battery.voltage")
	@Mapping(target = "gpsFixType", source = "message.gps.fixType")
	@Mapping(target = "gpsSatellites", source = "message.gps.satellites")
	@Mapping(target = "mode", source = "message.status.mode")
	@Mapping(target = "armed", source = "message.status.armed")
	@Mapping(target = "vn", source = "message.velocity.vn")
	@Mapping(target = "ve", source = "message.velocity.ve")
	@Mapping(target = "vd", source = "message.velocity.vd")
	@Mapping(target = "roll", source = "message.attitude.roll")
	@Mapping(target = "pitch", source = "message.attitude.pitch")
	@Mapping(target = "homeLat", source = "message.home.lat")
	@Mapping(target = "homeLon", source = "message.home.lon")
	@Mapping(target = "homeAltMsl", source = "message.home.altMsl")
	@Mapping(target = "terrainHeight", source = "message", qualifiedByName = "terrainHeight")
	@Mapping(target = "missionSeq", source = "message.status.missionSeq")
	@Mapping(target = "rtlAltitudeM", source = "message", qualifiedByName = "rtlAltitude")
	TelemetryEntity toEntity(TelemetryMessageDto message, Instant receivedAt, boolean late);

	/** Null unless both lat and lon are known. */
	@Named("point")
	default Point point(TelemetryMessageDto.Position position) {
		if (position == null || position.lat() == null || position.lon() == null) {
			return null;
		}
		return WGS84.createPoint(new Coordinate(position.lon(), position.lat()));
	}

	/** The ground's height only when the terrain data is OK (an unknown ground is not stored as one). */
	@Named("terrainHeight")
	default Double terrainHeight(TelemetryMessageDto message) {
		TelemetryMessageDto.Terrain terrain = message.terrain();
		return terrain != null && TelemetryMessageDto.TERRAIN_OK.equals(terrain.terrainStatus())
				? terrain.terrainHeight()
				: null;
	}

	@Named("rtlAltitude")
	default Double rtlAltitude(TelemetryMessageDto message) {
		return message.knownRtlAltitudeM();
	}

	/** Null when the position is unknown. */
	@Named("latitude")
	default Double latitude(Point position) {
		return position == null || position.isEmpty() ? null : position.getY();
	}

	/** Null when the position is unknown. */
	@Named("longitude")
	default Double longitude(Point position) {
		return position == null || position.isEmpty() ? null : position.getX();
	}

}
