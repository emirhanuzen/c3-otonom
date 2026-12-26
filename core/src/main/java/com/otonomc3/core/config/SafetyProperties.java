package com.otonomc3.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Safety actions the core takes by itself, under {@code otonom.safety.*}.
 *
 * @param autoLandOnCriticalBattery send LAND once when a drone in the air with a CRITICAL low-battery alarm is
 *                                  (or comes) within autoLandRadiusM of its home (CriticalBatteryLanding)
 * @param autoLandRadiusM           how near the home (m) the automatic LAND is sent
 */
@ConfigurationProperties("otonom.safety")
public record SafetyProperties(
		@DefaultValue("true") boolean autoLandOnCriticalBattery,
		@DefaultValue("300") double autoLandRadiusM) {

	public SafetyProperties {
		if (!(autoLandRadiusM > 0)) {
			throw new IllegalArgumentException("otonom.safety.auto-land-radius-m must be positive");
		}
	}

}
