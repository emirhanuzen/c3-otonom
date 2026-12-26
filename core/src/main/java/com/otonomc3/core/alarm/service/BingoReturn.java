package com.otonomc3.core.alarm.service;

import java.time.Clock;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Sends RTL once when a drone's BINGO alarm turns CRITICAL: its battery is at what it needs to fly home and
 * land, so it must head home now. What follows is the critical-battery landing's (CriticalBatteryLanding and
 * the autopilot's own battery failsafe): the drone lands near home.
 *
 * <p>Nothing is sent to a drone that is not in the air, that is landing (FlightPhase LANDING), that is in RTL
 * already (e.g. by its own low-battery failsafe), or that got the critical-battery LAND in this flight. RTL
 * goes at most once per flight: also after a restart of the core (whose new alarm comes again), an automatic
 * RTL sent since the drone's last TAKEOFF is not sent again. What was done, or why not, is added to the
 * alarm's message; the command carries {@link #COMMAND_NOTE}. Off with otonom.bingo.auto-rtl=false.
 */
@Slf4j
@Component
public class BingoReturn {

	public static final String COMMAND_NOTE = "Bingo (dönüş enerjisi) alarmı üzerine core tarafından otomatik "
			+ "gönderildi";
	public static final String ALARM_RTL_SENT = " · Otomatik eve dönüş (RTL) gönderildi";
	public static final String ALARM_RTL_FAILED = " · Otomatik eve dönüş (RTL) gönderilemedi: ";
	public static final String ALARM_LANDING = " · İHA iniyor; RTL gönderilmedi";
	public static final String ALARM_RETURNING = " · İHA zaten eve dönüyor; RTL gönderilmedi";
	public static final String ALARM_LANDING_SENT = " · Kritik batarya inişi gönderilmişti; RTL gönderilmedi";
	public static final String ALARM_SENT_BEFORE = " · Otomatik eve dönüş bu uçuşta zaten gönderilmişti; tekrar "
			+ "gönderilmedi";

	static final String RTL_MODE = "RTL";

	private static final Set<FlightPhase> IN_THE_AIR = EnumSet.of(FlightPhase.AIRBORNE, FlightPhase.TAKING_OFF);

	private final BingoProperties properties;
	private final DroneLiveStateService liveStateService;
	private final FlightPhaseResolver phaseResolver;
	private final CommandRepository commandRepository;
	private final CommandService commandService;
	private final AlarmService alarmService;
	private final Clock clock;

	/** The alarms handled in this run: one that goes to WARNING and back to CRITICAL is handled once. */
	private final Set<Long> handled = ConcurrentHashMap.newKeySet();

	public BingoReturn(BingoProperties properties, DroneLiveStateService liveStateService,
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
	public synchronized void onAlarm(AlarmService.AlarmRaisedEvent event) {
		AlarmDto alarm = event.alarm();
		if (!properties.autoRtl() || alarm.type() != AlarmType.BINGO || alarm.severity() != AlarmSeverity.CRITICAL
				|| alarm.clearedAt() != null || handled.contains(alarm.id())) {
			return;
		}
		int droneId = alarm.droneId();
		Optional<DroneLiveState> state = liveStateService.find(droneId);
		if (state.isEmpty()) {
			return;
		}
		FlightPhase phase = phaseResolver.resolve(state.get());
		if (phase != FlightPhase.LANDING && !IN_THE_AIR.contains(phase)) {
			return;
		}
		handled.add(alarm.id());
		String skip = skipReason(droneId, phase, state.get());
		if (skip != null) {
			log.info("Bingo of drone {}: no automatic RTL ({})", droneId, skip.strip());
			alarmService.appendMessage(alarm.id(), skip);
			return;
		}
		try {
			CommandDto command = commandService.issue(droneId, CommandType.RTL, null, COMMAND_NOTE);
			log.warn("Bingo of drone {}: automatic RTL sent ({})", droneId, command.id());
			alarmService.appendMessage(alarm.id(), ALARM_RTL_SENT);
		} catch (RuntimeException e) {
			log.error("Bingo of drone {}: automatic RTL could not be sent: {}", droneId, e.toString());
			alarmService.appendMessage(alarm.id(), ALARM_RTL_FAILED + e.getMessage());
		}
	}

	/** Why no RTL goes, as the alarm's suffix; null when it goes. */
	private String skipReason(int droneId, FlightPhase phase, DroneLiveState state) {
		if (phase == FlightPhase.LANDING) {
			return ALARM_LANDING;
		}
		if (state.message().status() != null && RTL_MODE.equals(state.message().status().mode())) {
			return ALARM_RETURNING;
		}
		if (CriticalBatteryLanding.sentThisFlight(commandRepository, clock, droneId, CommandType.RTL, COMMAND_NOTE)) {
			return ALARM_SENT_BEFORE;
		}
		if (CriticalBatteryLanding.sentThisFlight(commandRepository, clock, droneId, CommandType.LAND,
				CriticalBatteryLanding.COMMAND_NOTE)) {
			return ALARM_LANDING_SENT;
		}
		return null;
	}

}
