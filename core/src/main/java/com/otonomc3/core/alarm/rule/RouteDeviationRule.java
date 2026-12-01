package com.otonomc3.core.alarm.rule;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.config.AlarmProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.stereotype.Component;

/**
 * ROUTE_DEVIATION (WARNING): in AUTO, the autopilot's cross-track error (navigation.xtrackError, the
 * distance off the line to the current waypoint) has been larger than xtrack-warn-m for at least
 * xtrack-warn-duration ("Rotadan sapma: 95 m"). A short swing, e.g. in a turn, does not raise it.
 *
 * <p>The time it started is kept per drone and forgotten as soon as the error is back within the
 * limit, unknown, or the mode is not AUTO. While the link is not ONLINE the rule says nothing and
 * keeps that time, as the other rules keep their state on old data.
 */
@Component
public class RouteDeviationRule implements AlarmRule {

	static final String AUTO_MODE = "AUTO";

	private final AlarmProperties properties;
	private final Clock clock;

	/** droneId -> when its error went above the limit. */
	private final Map<Integer, Instant> since = new ConcurrentHashMap<>();

	public RouteDeviationRule(AlarmProperties properties, Clock clock) {
		this.properties = properties;
		this.clock = clock;
	}

	@Override
	public Optional<AlarmCondition> evaluate(DroneLiveState state) {
		if (state.linkStatus() != LinkStatus.ONLINE) {
			return Optional.empty();
		}
		TelemetryMessageDto message = state.message();
		Double xtrack = message.navigation() == null ? null : message.navigation().xtrackError();
		String mode = message.status() == null || message.status().mode() == null ? null
				: message.status().mode().trim().toUpperCase(Locale.ROOT);
		if (xtrack == null || !AUTO_MODE.equals(mode) || Math.abs(xtrack) <= properties.xtrackWarnM()) {
			since.remove(state.droneId());
			return Optional.empty();
		}
		Instant now = clock.instant();
		Instant start = since.computeIfAbsent(state.droneId(), id -> now);
		if (Duration.between(start, now).compareTo(properties.xtrackWarnDuration()) < 0) {
			return Optional.empty();
		}
		return Optional.of(new AlarmCondition(AlarmType.ROUTE_DEVIATION, AlarmSeverity.WARNING,
				String.format(Locale.ROOT, "Rotadan sapma: %.0f m (en fazla %.0f m)", Math.abs(xtrack),
						properties.xtrackWarnM())));
	}

}
