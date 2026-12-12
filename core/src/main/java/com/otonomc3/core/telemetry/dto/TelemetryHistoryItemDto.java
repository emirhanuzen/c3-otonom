package com.otonomc3.core.telemetry.dto;

import java.time.Instant;
import java.util.UUID;


/**
 * One stored telemetry snapshot as returned by the history API. Units are the
 * same as in {@link TelemetryMessageDto}; lat and lon are null when the position is unknown.
 */
public record TelemetryHistoryItemDto(
		UUID sessionId,
		Long seq,
		Instant timestamp,
		Instant receivedAt,
		boolean late,
		Double lat,
		Double lon,
		Double altMsl,
		Double altRel,
		Double heading,
		Double groundSpeed,
		Double airSpeed,
		Double climbRate,
		Integer batteryPercent,
		Double batteryVoltage,
		Integer gpsFixType,
		Integer gpsSatellites,
		String mode,
		Boolean armed) {
}
