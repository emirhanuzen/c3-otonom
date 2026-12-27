package com.otonomc3.core.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the scheduled operations (docs/design/saatli-operasyon.md), under {@code otonom.operation.*}.
 *
 * @param missedWindow      how long after its planned time an operation may still start
 * @param minBatteryPercent a preflight check passes only with more battery than this
 * @param minGpsFixType     the GPS fix type a preflight check needs (3: 3D)
 */
@ConfigurationProperties("otonom.operation")
public record OperationProperties(
		@DefaultValue("15m") Duration missedWindow,
		@DefaultValue("30") int minBatteryPercent,
		@DefaultValue("3") int minGpsFixType) {

	public OperationProperties {
		if (missedWindow.isNegative() || missedWindow.isZero()) {
			throw new IllegalArgumentException("otonom.operation.missed-window must be greater than 0");
		}
		if (minBatteryPercent < 0 || minBatteryPercent > 100) {
			throw new IllegalArgumentException("otonom.operation.min-battery-percent must be in [0, 100]");
		}
	}

}
