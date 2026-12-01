package com.otonomc3.core.alarm.rule;

import java.util.Locale;
import java.util.Optional;

import com.otonomc3.core.config.AlarmProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.stereotype.Component;

/**
 * TERRAIN_CLEARANCE (CRITICAL): an airborne drone is less than terrain-clearance-m above the ground
 * under it ("Araziye yakın: 32 m"). The height above the ground (terrain.agl) counts only while the
 * terrain data is OK.
 *
 * <p>Airborne here means armed and at least terrain-clearance-m above home (position.altRel): take-off
 * and landing happen near home, where the drone is low above home and the ground alike, so they do
 * not raise it; rising ground under a drone flying high above home does. Unknown values never
 * trigger it.
 */
@Component
public class TerrainClearanceRule implements AlarmRule {

	private final AlarmProperties properties;

	public TerrainClearanceRule(AlarmProperties properties) {
		this.properties = properties;
	}

	@Override
	public Optional<AlarmCondition> evaluate(DroneLiveState state) {
		if (state.linkStatus() != LinkStatus.ONLINE) {
			return Optional.empty();
		}
		TelemetryMessageDto message = state.message();
		Double agl = message.terrain() == null ? null : message.terrain().knownAgl();
		Boolean armed = message.status() == null ? null : message.status().armed();
		Double altRel = message.position() == null ? null : message.position().altRel();
		double clearance = properties.terrainClearanceM();
		if (agl == null || altRel == null || !Boolean.TRUE.equals(armed) || altRel < clearance || agl >= clearance) {
			return Optional.empty();
		}
		return Optional.of(new AlarmCondition(AlarmType.TERRAIN_CLEARANCE, AlarmSeverity.CRITICAL,
				String.format(Locale.ROOT, "Araziye yakın: %.0f m (en az %.0f m)", agl, clearance)));
	}

}
