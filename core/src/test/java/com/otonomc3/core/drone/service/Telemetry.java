package com.otonomc3.core.drone.service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;

/** Builds telemetry for the flight phase tests: drone 1 with only the given values known. */
public final class Telemetry {

	public static final Instant T0 = Instant.parse("2026-12-01T12:00:00Z");

	private int id = 1;
	private String mode = "AUTO";
	private Boolean armed;
	private Double altRel;
	private Double agl;
	private String terrainStatus;
	private Double groundSpeed;
	private Double airSpeed;
	private Integer battery;
	private Integer gpsFix;
	private double lat = 38.6;
	private double lon = 39.3;
	private TelemetryMessageDto.Home home;
	private Integer missionSeq;
	private TelemetryMessageDto.SimFaults simFaults;

	public static Telemetry drone() {
		return new Telemetry();
	}

	/**
	 * Whose telemetry it is (default 1). A test with the real database gives its own drone's id: the phase of a drone
	 * is also read from its commands, and drone 1 of the developer's database has flown.
	 */
	public Telemetry id(int value) {
		id = value;
		return this;
	}

	public Telemetry mode(String value) {
		mode = value;
		return this;
	}

	public Telemetry armed(Boolean value) {
		armed = value;
		return this;
	}

	public Telemetry altRel(Double value) {
		altRel = value;
		return this;
	}

	/** Above the ground with terrain data OK. */
	public Telemetry agl(Double value) {
		agl = value;
		terrainStatus = TelemetryMessageDto.TERRAIN_OK;
		return this;
	}

	public Telemetry terrainStatus(String value) {
		terrainStatus = value;
		return this;
	}

	public Telemetry groundSpeed(Double value) {
		groundSpeed = value;
		return this;
	}

	public Telemetry airSpeed(Double value) {
		airSpeed = value;
		return this;
	}

	public Telemetry battery(Integer percent) {
		battery = percent;
		return this;
	}

	public Telemetry gpsFix(Integer fixType) {
		gpsFix = fixType;
		return this;
	}

	/** Where the drone is (default 38.6, 39.3); only sent with an altRel. */
	public Telemetry at(double latitude, double longitude) {
		lat = latitude;
		lon = longitude;
		return this;
	}

	/** The autopilot's home (unknown by default). */
	public Telemetry home(double latitude, double longitude) {
		home = new TelemetryMessageDto.Home(latitude, longitude, 1000.0);
		return this;
	}

	public Telemetry simFaults(TelemetryMessageDto.SimFaults value) {
		simFaults = value;
		return this;
	}

	public Telemetry missionSeq(Integer value) {
		missionSeq = value;
		return this;
	}

	public TelemetryMessageDto message() {
		TelemetryMessageDto.Position position = altRel == null ? null
				: new TelemetryMessageDto.Position(lat, lon, 1000.0 + altRel, altRel, 90.0);
		TelemetryMessageDto.Velocity velocity = groundSpeed == null && airSpeed == null ? null
				: new TelemetryMessageDto.Velocity(groundSpeed, airSpeed, 0.0);
		TelemetryMessageDto.Terrain terrain = terrainStatus == null ? null
				: new TelemetryMessageDto.Terrain(agl == null ? null : 900.0, agl, terrainStatus);
		TelemetryMessageDto.Status status = armed == null && mode == null ? null
				: new TelemetryMessageDto.Status(mode, armed, null, null, missionSeq);
		TelemetryMessageDto.Battery batteryValue = battery == null ? null
				: new TelemetryMessageDto.Battery(battery, 11.1);
		return new TelemetryMessageDto(2, UUID.nameUUIDFromBytes(new byte[] { 1 }), id, 1L, T0, position, velocity,
				batteryValue, gpsFix == null ? null : new TelemetryMessageDto.Gps(gpsFix, 10), status, home, null, terrain, null, simFaults);
	}

	public DroneLiveState state() {
		return state(LinkStatus.ONLINE);
	}

	public DroneLiveState state(LinkStatus linkStatus) {
		return new DroneLiveState(message(), T0, Duration.ZERO, linkStatus);
	}

}
