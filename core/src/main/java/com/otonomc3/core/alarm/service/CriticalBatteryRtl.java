package com.otonomc3.core.alarm.service;

import java.time.Clock;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.SafetyProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Sends RTL when a drone in the air (FlightPhase AIRBORNE or TAKING_OFF) gets a CRITICAL low-battery
 * alarm, unless otonom.safety.auto-rtl-on-critical-battery is off or an RTL or LAND went to the drone
 * within otonom.safety.auto-rtl-cooldown. A landing drone is left to land. What was done (or why it
 * could not be) is added to the alarm's message; the command carries a note saying the core sent it.
 */
@Slf4j
@Component
public class CriticalBatteryRtl {

	public static final String COMMAND_NOTE = "Kritik batarya alarmı üzerine core tarafından otomatik gönderildi";
	public static final String ALARM_SENT = " · Otomatik eve dönüş (RTL) gönderildi";
	public static final String ALARM_FAILED = " · Otomatik eve dönüş (RTL) gönderilemedi: ";

	private static final Set<CommandType> RETURN_COMMANDS = EnumSet.of(CommandType.RTL, CommandType.LAND);
	private static final Set<FlightPhase> IN_THE_AIR = EnumSet.of(FlightPhase.AIRBORNE, FlightPhase.TAKING_OFF);

	private final SafetyProperties properties;
	private final DroneLiveStateService liveStateService;
	private final FlightPhaseResolver phaseResolver;
	private final CommandRepository commandRepository;
	private final CommandService commandService;
	private final AlarmService alarmService;
	private final Clock clock;

	public CriticalBatteryRtl(SafetyProperties properties, DroneLiveStateService liveStateService,
			FlightPhaseResolver phaseResolver, CommandRepository commandRepository, CommandService commandService,
			AlarmService alarmService, Clock clock) {
		this.properties = properties;
		this.liveStateService = liveStateService;
		this.phaseResolver = phaseResolver;
		this.commandRepository = commandRepository;
		this.commandService = commandService;
		this.alarmService = alarmService;
		this.clock = clock;
	}

	@EventListener
	public void onAlarm(AlarmService.AlarmRaisedEvent event) {
		AlarmDto alarm = event.alarm();
		if (!properties.autoRtlOnCriticalBattery() || alarm.type() != AlarmType.LOW_BATTERY
				|| alarm.severity() != AlarmSeverity.CRITICAL || alarm.clearedAt() != null) {
			return;
		}
		int droneId = alarm.droneId();
		Optional<DroneLiveState> state = liveStateService.find(droneId);
		if (state.isEmpty() || !IN_THE_AIR.contains(phaseResolver.resolve(state.get()))) {
			return;
		}
		if (commandRepository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(droneId, RETURN_COMMANDS,
				clock.instant().minus(properties.autoRtlCooldown()))) {
			log.info("Critical battery of drone {}: an RTL or LAND was sent recently, no automatic RTL", droneId);
			return;
		}
		try {
			CommandDto command = commandService.issue(droneId, CommandType.RTL, null, COMMAND_NOTE);
			log.warn("Critical battery of drone {}: automatic RTL sent ({})", droneId, command.id());
			alarmService.appendMessage(alarm.id(), ALARM_SENT);
		} catch (RuntimeException e) {
			log.error("Critical battery of drone {}: automatic RTL could not be sent: {}", droneId, e.toString());
			alarmService.appendMessage(alarm.id(), ALARM_FAILED + e.getMessage());
		}
	}

}
