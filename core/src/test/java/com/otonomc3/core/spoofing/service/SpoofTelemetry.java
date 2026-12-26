package com.otonomc3.core.spoofing.service;

import java.time.Instant;
import java.util.UUID;

import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;

/**
 * Builds the telemetry of the GPS spoofing tests: drone 1 airborne in AUTO at 100 m above home, flying 22 m/s with
 * an airspeed of 22 m/s, a clean 3D fix (12 satellites, HDOP 0.8) whose raw position and altitude match the EKF's,
 * EKF test ratios of 0.1 and a 2 m/s wind. Each setter changes one value.
 */
final class SpoofTelemetry {

	static final Instant T0 = Instant.parse("2026-12-27T10:00:00Z");
	static final double LAT = 38.6;
	static final double LON = 39.3;
	/** Metres per degree of latitude (haversine with the detector's earth radius). */
	static final double M_PER_DEG_LAT = 6_371_000 * Math.PI / 180;

	private Instant timestamp = T0;
	private boolean armed = true;
	private Double altRel = 100.0;
	private Double baroAlt = 1100.0;
	private Double groundSpeed = 22.0;
	private Double airSpeed = 22.0;
	private Integer fixType = 3;
	private Integer satellites = 12;
	private Double gpsLat = LAT;
	private Double gpsLon = LON;
	private Double gpsAlt = 1100.0;
	private Double gpsSpeed = 22.0;
	private Double hdop = 0.8;
	private boolean hasEkf = true;
	private Integer ekfFlags = 0x1FF;
	private Double velocityVariance = 0.1;
	private Double posHorizVariance = 0.1;
	private Double windSpeed = 2.0;

	static SpoofTelemetry flying() {
		return new SpoofTelemetry();
	}

	/** The message's own timestamp, seconds after T0. */
	SpoofTelemetry at(double seconds) {
		timestamp = T0.plusMillis(Math.round(seconds * 1000));
		return this;
	}

	SpoofTelemetry onGround() {
		armed = false;
		altRel = 0.0;
		groundSpeed = 0.0;
		airSpeed = 0.0;
		gpsSpeed = 0.0;
		return this;
	}

	/** The raw GPS position this many metres north of LAT. */
	SpoofTelemetry gpsNorthM(double metres) {
		gpsLat = LAT + metres / M_PER_DEG_LAT;
		return this;
	}

	SpoofTelemetry gpsPosition(Double lat, Double lon) {
		gpsLat = lat;
		gpsLon = lon;
		return this;
	}

	SpoofTelemetry gpsAlt(Double value) {
		gpsAlt = value;
		return this;
	}

	SpoofTelemetry baroAlt(Double value) {
		baroAlt = value;
		return this;
	}

	SpoofTelemetry gpsSpeed(Double value) {
		gpsSpeed = value;
		return this;
	}

	SpoofTelemetry groundSpeed(Double value) {
		groundSpeed = value;
		return this;
	}

	SpoofTelemetry airSpeed(Double value) {
		airSpeed = value;
		return this;
	}

	SpoofTelemetry wind(Double value) {
		windSpeed = value;
		return this;
	}

	SpoofTelemetry fixType(Integer value) {
		fixType = value;
		return this;
	}

	SpoofTelemetry satellites(Integer value) {
		satellites = value;
		return this;
	}

	SpoofTelemetry hdop(Double value) {
		hdop = value;
		return this;
	}

	SpoofTelemetry ekfFlags(Integer value) {
		ekfFlags = value;
		return this;
	}

	SpoofTelemetry ekfVariance(Double velocity, Double posHoriz) {
		velocityVariance = velocity;
		posHorizVariance = posHoriz;
		return this;
	}

	/** No EKF_STATUS_REPORT (an older adapter): the ekf object is null. */
	SpoofTelemetry noEkf() {
		hasEkf = false;
		return this;
	}

	/** An older adapter: none of the new fields (raw GPS, EKF, wind). */
	SpoofTelemetry olderAdapter() {
		gpsLat = null;
		gpsLon = null;
		gpsAlt = null;
		gpsSpeed = null;
		hdop = null;
		hasEkf = false;
		windSpeed = null;
		return this;
	}

	TelemetryMessageDto message() {
		TelemetryMessageDto.Position position = new TelemetryMessageDto.Position(LAT, LON, baroAlt, altRel, 0.0);
		TelemetryMessageDto.Velocity velocity = new TelemetryMessageDto.Velocity(groundSpeed, airSpeed, 0.0);
		TelemetryMessageDto.Gps gps = new TelemetryMessageDto.Gps(fixType, satellites, gpsLat, gpsLon, gpsAlt,
				gpsSpeed, hdop);
		TelemetryMessageDto.Status status = new TelemetryMessageDto.Status("AUTO", armed);
		TelemetryMessageDto.Ekf ekf = hasEkf
				? new TelemetryMessageDto.Ekf(ekfFlags, velocityVariance, posHorizVariance, 0.05) : null;
		TelemetryMessageDto.Wind wind = windSpeed == null ? null : new TelemetryMessageDto.Wind(windSpeed, 270.0);
		return new TelemetryMessageDto(2, UUID.nameUUIDFromBytes(new byte[] { 1 }), 1, 1L, timestamp, position,
				velocity, new TelemetryMessageDto.Battery(80, 15.8), gps, status, null, null, null, null, null, ekf,
				wind);
	}

}
