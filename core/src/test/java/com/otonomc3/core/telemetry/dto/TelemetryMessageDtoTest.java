package com.otonomc3.core.telemetry.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TelemetryMessageDtoTest {

	private final JsonMapper jsonMapper = JsonMapper.builder().build();

	@Test
	void readsSchemaVersion2Snapshot() {
		String json = """
				{"schemaVersion":2,"droneId":3,"sessionId":"6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e","seq":42,
				 "timestamp":"2026-10-24T12:34:56.789Z",
				 "position":{"lat":39.9207123,"lon":32.8541234,"altMsl":950.12,"altRel":50.5,"heading":271.3},
				 "velocity":{"groundSpeed":12.34,"airSpeed":null,"climbRate":-0.5},
				 "battery":{"percent":87,"voltage":12.45},
				 "gps":{"fixType":3,"satellites":14},
				 "status":{"mode":"AUTO","armed":true},
				 "someFutureField":{"x":1}}
				""";

		TelemetryMessageDto message = jsonMapper.readValue(json, TelemetryMessageDto.class);

		assertThat(message.schemaVersion()).isEqualTo(2);
		assertThat(message.droneId()).isEqualTo(3);
		assertThat(message.sessionId()).isEqualTo(UUID.fromString("6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e"));
		assertThat(message.seq()).isEqualTo(42L);
		assertThat(message.timestamp()).isEqualTo(Instant.parse("2026-10-24T12:34:56.789Z"));
		assertThat(message.position()).isEqualTo(
				new TelemetryMessageDto.Position(39.9207123, 32.8541234, 950.12, 50.5, 271.3));
		assertThat(message.velocity()).isEqualTo(new TelemetryMessageDto.Velocity(12.34, null, -0.5));
		assertThat(message.battery()).isEqualTo(new TelemetryMessageDto.Battery(87, 12.45));
		assertThat(message.gps()).isEqualTo(new TelemetryMessageDto.Gps(3, 14));
		assertThat(message.status()).isEqualTo(new TelemetryMessageDto.Status("AUTO", true));
	}

	@Test
	void readsTheNedGroundVelocityAndTakesItAsUnknownFromAnOlderAdapter() {
		String json = """
				{"schemaVersion":2,"droneId":1,"seq":0,
				 "velocity":{"groundSpeed":22.0,"airSpeed":21.5,"climbRate":3.1,"vn":19.5,"ve":-10.25,"vd":-3.1}}
				""";

		TelemetryMessageDto.Velocity velocity = jsonMapper.readValue(json, TelemetryMessageDto.class).velocity();

		assertThat(velocity).isEqualTo(new TelemetryMessageDto.Velocity(22.0, 21.5, 3.1, 19.5, -10.25, -3.1));
		// An older adapter sends the three VFR_HUD speeds only: the NED part is unknown, nothing else changes.
		TelemetryMessageDto.Velocity older = jsonMapper.readValue("""
				{"schemaVersion":2,"droneId":1,"seq":0,"velocity":{"groundSpeed":22.0,"airSpeed":21.5,"climbRate":3.1}}
				""", TelemetryMessageDto.class).velocity();
		assertThat(older).isEqualTo(new TelemetryMessageDto.Velocity(22.0, 21.5, 3.1));
		assertThat(older.vn()).isNull();
		assertThat(older.vd()).isNull();
	}

	@Test
	void readsTheSimulatorFaultsAndTakesThemAsUnknownWhenMissing() {
		String json = """
				{"schemaVersion":2,"droneId":1,"sessionId":"6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e","seq":0,
				 "timestamp":"2026-10-24T12:34:56.789Z",
				 "simFaults":{"batteryDrain":true,"batteryDrainFactor":4.0,"batteryCapacityLimited":false,
				              "batteryCapacityAh":0.0,"gpsLoss":null,"lowRtlAltitude":false,"rtlAltitudeM":100.0,
				              "someFutureFault":true}}
				""";

		TelemetryMessageDto message = jsonMapper.readValue(json, TelemetryMessageDto.class);

		assertThat(message.simFaults()).isEqualTo(
				new TelemetryMessageDto.SimFaults(true, 4.0, false, 0.0, null, false, 100.0));
		assertThat(jsonMapper.readValue("""
				{"schemaVersion":2,"droneId":1,"seq":0,"simFaults":null}
				""", TelemetryMessageDto.class).simFaults()).isNull();
		assertThat(jsonMapper.readValue("""
				{"schemaVersion":2,"droneId":1,"seq":0}
				""", TelemetryMessageDto.class).simFaults()).isNull();
	}

	@Test
	void readsTheGpsSpoofingInputsAndTakesThemAsUnknownFromAnOlderAdapter() {
		// docs/design/gps-sahteciligi.md, section 2: raw GPS, EKF health and wind, added without a schema version change.
		String json = """
				{"schemaVersion":2,"droneId":1,"seq":0,
				 "gps":{"fixType":3,"satellites":12,"lat":38.6063123,"lon":39.2914123,"altMsl":1052.35,
				        "groundSpeed":23.46,"hdop":0.79},
				 "ekf":{"flags":33703,"velocityVariance":0.123,"posHorizVariance":0.988,"posVertVariance":0.0},
				 "wind":{"speed":4.57,"direction":271.1},
				 "simFaults":{"gpsSpoofing":true}}
				""";

		TelemetryMessageDto message = jsonMapper.readValue(json, TelemetryMessageDto.class);

		assertThat(message.gps()).isEqualTo(
				new TelemetryMessageDto.Gps(3, 12, 38.6063123, 39.2914123, 1052.35, 23.46, 0.79));
		assertThat(message.ekf()).isEqualTo(new TelemetryMessageDto.Ekf(33703, 0.123, 0.988, 0.0));
		assertThat(message.ekf().gpsGlitching()).isTrue();            // 33703 = 0x83A7: bit 15 set
		assertThat(new TelemetryMessageDto.Ekf(0x1FF, null, null, null).gpsGlitching()).isFalse();
		assertThat(new TelemetryMessageDto.Ekf(null, 0.1, 0.1, 0.1).gpsGlitching()).isNull();
		assertThat(message.wind()).isEqualTo(new TelemetryMessageDto.Wind(4.57, 271.1));
		assertThat(message.simFaults().gpsSpoofing()).isTrue();

		TelemetryMessageDto older = jsonMapper.readValue("""
				{"schemaVersion":2,"droneId":1,"seq":0,"gps":{"fixType":3,"satellites":14},
				 "simFaults":{"gpsLoss":false}}
				""", TelemetryMessageDto.class);
		assertThat(older.gps()).isEqualTo(new TelemetryMessageDto.Gps(3, 14));
		assertThat(older.gps().lat()).isNull();
		assertThat(older.ekf()).isNull();
		assertThat(older.wind()).isNull();
		assertThat(older.simFaults().gpsSpoofing()).isNull();
	}

	@Test
	void readsTheOnboardFenceFieldsOfTheStatus() {
		String json = """
				{"schemaVersion":2,"droneId":1,"sessionId":"6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e","seq":0,
				 "timestamp":"2026-10-24T12:34:56.789Z",
				 "status":{"mode":"RTL","armed":true,"fenceBreached":true,"fenceBreachCount":2}}
				""";

		TelemetryMessageDto message = jsonMapper.readValue(json, TelemetryMessageDto.class);

		assertThat(message.status()).isEqualTo(new TelemetryMessageDto.Status("RTL", true, true, 2));
	}

	@Test
	void readsTheRtlAltitudeOfTheStatus() {
		String json = """
				{"schemaVersion":2,"droneId":1,"sessionId":"6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e","seq":0,
				 "timestamp":"2026-10-24T12:34:56.789Z",
				 "status":{"mode":"AUTO","armed":true,"rtlAltitudeM":130.0}}
				""";

		TelemetryMessageDto message = jsonMapper.readValue(json, TelemetryMessageDto.class);

		assertThat(message.status().rtlAltitudeM()).isEqualTo(130.0);
		assertThat(message.knownRtlAltitudeM()).isEqualTo(130.0);
		// An older adapter's message has no such field.
		TelemetryMessageDto older = jsonMapper.readValue(json.replace(",\"rtlAltitudeM\":130.0", ""),
				TelemetryMessageDto.class);
		assertThat(older.status()).isEqualTo(new TelemetryMessageDto.Status("AUTO", true));
		assertThat(older.knownRtlAltitudeM()).isNull();
	}

	@Test
	void readsTheMissionSeqOfTheStatus() {
		// The edge adapter's status.missionSeq (MAVLink MISSION_CURRENT.seq), which MissionProgressService follows.
		String json = """
				{"schemaVersion":2,"droneId":1,"sessionId":"6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e","seq":0,
				 "timestamp":"2026-10-24T12:34:56.789Z",
				 "status":{"mode":"AUTO","armed":true,"fenceBreached":null,"fenceBreachCount":null,"missionSeq":3}}
				""";

		TelemetryMessageDto message = jsonMapper.readValue(json, TelemetryMessageDto.class);

		assertThat(message.status().missionSeq()).isEqualTo(3);
	}

	@Test
	void missingAndNullSectionsBecomeNull() {
		String json = """
				{"schemaVersion":2,"droneId":1,"sessionId":"6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e","seq":0,
				 "timestamp":"2026-10-24T12:34:56.789Z","position":null}
				""";

		TelemetryMessageDto message = jsonMapper.readValue(json, TelemetryMessageDto.class);

		assertThat(message.position()).isNull();
		assertThat(message.velocity()).isNull();
		assertThat(message.status()).isNull();
	}

}
