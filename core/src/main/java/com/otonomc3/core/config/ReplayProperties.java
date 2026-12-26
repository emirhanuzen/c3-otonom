package com.otonomc3.core.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the flight replay (docs/design/3d-gorunum.md, section 3), under {@code otonom.replay.*}.
 *
 * @param maxSamples  most samples one track response may hold (drones x hz x seconds); a longer window is refused
 * @param allowedHz   the sample rates a track may be asked at, samples per second per drone
 * @param defaultHz   the rate when none is given; must be one of allowedHz
 * @param liveMargin  a running operation is replayed up to now minus this, so its last samples are complete
 */
@ConfigurationProperties("otonom.replay")
public record ReplayProperties(
		@DefaultValue("100000") int maxSamples,
		@DefaultValue({ "0.2", "1", "2", "10" }) List<Double> allowedHz,
		@DefaultValue("2") double defaultHz,
		@DefaultValue("2s") Duration liveMargin) {

	public ReplayProperties {
		if (maxSamples <= 0) {
			throw new IllegalArgumentException("otonom.replay.max-samples must be greater than 0");
		}
		if (allowedHz.isEmpty() || allowedHz.stream().anyMatch(hz -> hz <= 0 || hz > 10)) {
			throw new IllegalArgumentException("otonom.replay.allowed-hz must hold rates in (0, 10]: " + allowedHz);
		}
		if (!allowedHz.contains(defaultHz)) {
			throw new IllegalArgumentException(
					"otonom.replay.default-hz (" + defaultHz + ") must be one of allowed-hz " + allowedHz);
		}
		allowedHz = List.copyOf(allowedHz);
	}

}
