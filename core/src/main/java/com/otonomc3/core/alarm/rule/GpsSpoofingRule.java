package com.otonomc3.core.alarm.rule;

import java.time.Clock;
import java.util.Optional;

import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.spoofing.service.GpsSpoofingDetector;
import org.springframework.stereotype.Component;

/**
 * GPS_SPOOFING (docs/design/gps-sahteciligi.md, section 4): WARNING "GPS sahteciliği şüphesi" with one symptom,
 * CRITICAL "GPS sahteciliği olası" with otonom.gps-spoofing.critical-symptoms (at least 2) of them. The symptoms,
 * their durations and holds are {@link GpsSpoofingDetector}'s; the engine's clear-after comes on top.
 *
 * <p>Only airborne drones whose link is ONLINE are checked. While the link is not ONLINE the rule says nothing and
 * leaves the detector's state as it is (the engine freezes the alarm meanwhile), so old data never raises or
 * changes anything. Only a warning: nothing is sent to the drone.
 */
@Component
public class GpsSpoofingRule implements AlarmRule {

	private final GpsSpoofingDetector detector;
	private final Clock clock;

	public GpsSpoofingRule(GpsSpoofingDetector detector, Clock clock) {
		this.detector = detector;
		this.clock = clock;
	}

	@Override
	public Optional<AlarmCondition> evaluate(DroneLiveState state) {
		if (state.linkStatus() != LinkStatus.ONLINE || state.message().droneId() == null) {
			return Optional.empty();
		}
		return detector.evaluate(state.droneId(), state.message(), clock.instant())
				.map(assessment -> new AlarmCondition(AlarmType.GPS_SPOOFING, assessment.level(),
						assessment.message()));
	}

}
