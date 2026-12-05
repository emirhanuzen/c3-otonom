package com.otonomc3.core.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Safety actions the core takes by itself, under {@code otonom.safety.*}.
 *
 * @param autoRtlOnCriticalBattery send RTL when a drone in the air gets a CRITICAL low-battery alarm
 * @param autoRtlCooldown          no automatic RTL when an RTL or LAND went to the drone within this time
 */
@ConfigurationProperties("otonom.safety")
public record SafetyProperties(
		@DefaultValue("true") boolean autoRtlOnCriticalBattery,
		@DefaultValue("30s") Duration autoRtlCooldown) {
}
