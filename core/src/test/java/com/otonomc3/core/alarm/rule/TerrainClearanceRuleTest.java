package com.otonomc3.core.alarm.rule;

import static com.otonomc3.core.alarm.AlarmTestData.drone;
import static com.otonomc3.core.alarm.AlarmTestData.properties;
import static org.assertj.core.api.Assertions.assertThat;

import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.Test;

/** Default clearance: 40 m above the ground. */
class TerrainClearanceRuleTest {

	private final TerrainClearanceRule rule = new TerrainClearanceRule(properties());

	@Test
	void airborneDroneCloseToTheGroundIsCritical() {
		assertThat(rule.evaluate(drone(1).altRel(140.0).agl(32.0).build())).hasValueSatisfying(condition -> {
			assertThat(condition.type()).isEqualTo(AlarmType.TERRAIN_CLEARANCE);
			assertThat(condition.severity()).isEqualTo(AlarmSeverity.CRITICAL);
			assertThat(condition.message()).startsWith("Araziye yakın: 32 m");
		});
	}

	@Test
	void clearanceOrMoreIsFine() {
		assertThat(rule.evaluate(drone(1).altRel(140.0).agl(40.0).build())).isEmpty();
	}

	@Test
	void takeOffAndLandingNearHomeTriggerNothing() {
		// Low above home and the ground alike.
		assertThat(rule.evaluate(drone(1).altRel(15.0).agl(15.0).build())).isEmpty();
		assertThat(rule.evaluate(drone(1).status("AUTO", false).altRel(140.0).agl(10.0).build())).isEmpty();
	}

	@Test
	void unknownOrUnreliableTerrainTriggersNothing() {
		assertThat(rule.evaluate(drone(1).altRel(140.0).build())).isEmpty();
		assertThat(rule.evaluate(drone(1).altRel(140.0)
				.terrain(new TelemetryMessageDto.Terrain(900.0, 10.0, "PENDING")).build())).isEmpty();
		assertThat(rule.evaluate(drone(1).altRel(null).agl(10.0).build())).isEmpty();
		assertThat(rule.evaluate(drone(1).status("AUTO", null).altRel(140.0).agl(10.0).build())).isEmpty();
	}

	@Test
	void notEvaluatedWithoutOnlineLink() {
		assertThat(rule.evaluate(drone(1).altRel(140.0).agl(10.0).link(LinkStatus.STALE).build())).isEmpty();
	}

}
