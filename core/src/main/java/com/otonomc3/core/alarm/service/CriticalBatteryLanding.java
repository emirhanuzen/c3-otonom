package com.otonomc3.core.alarm.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.SafetyProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingService;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The core's backup of the autopilot's battery failsafe: lands a drone with a CRITICAL low-battery alarm at
 * its home, once.
 *
 * <p>The autopilot acts first and needs no link (the edge adapter sets BATT_FS_LOW_ACT = RTL and
 * BATT_FS_CRT_ACT = Land, which flies the landing sequence of every ROUTE / MISSION_UPLOAD: home first, then
 * the landing). The core only makes sure a drone that is not landing yet does land when it is near home:
 * <ul>
 * <li>a drone already landing (FlightPhase LANDING: a LAND, the landing sequence, a landing mode) gets
 * nothing;</li>
 * <li>a drone in the air within otonom.safety.auto-land-radius-m of its home gets LAND (LandingService plans
 * it) right away;</li>
 * <li>a drone farther away gets nothing now, RTL included (its autopilot is already on the way home, or will
 * be at its own critical level); its telemetry is watched, and LAND is sent once it comes within the radius,
 * unless it started landing, landed or the alarm cleared before.</li>
 * </ul>
 * LAND goes at most once per flight: also after a restart of the core (whose new alarm comes again), an
 * automatic LAND sent since the drone's last TAKEOFF (or, without one, within {@link #FLIGHT_MEMORY}) is not
 * sent again. What was done, or why not, is added to the alarm's message; the command carries
 * {@link #COMMAND_NOTE}.
 */
@Slf4j
@Component
public class CriticalBatteryLanding {

	public static final String COMMAND_NOTE = "Kritik batarya alarmı üzerine core tarafından otomatik gönderildi";
	public static final String ALARM_LAND_SENT = " · Ev yakınında; otomatik iniş (LAND) gönderildi";
	public static final String ALARM_LAND_SENT_ON_ARRIVAL = " · Eve yaklaştı; otomatik iniş (LAND) gönderildi";
	public static final String ALARM_LAND_FAILED = " · Otomatik iniş (LAND) gönderilemedi: ";
	public static final String ALARM_ALREADY_LANDING = " · İHA zaten iniyor; komut gönderilmedi";
	public static final String ALARM_STARTED_LANDING = " · İHA inişe geçti; komut gönderilmedi";
	/** %d: the radius (m). */
	public static final String ALARM_RETURNING = " · İHA zaten eve dönüyor; evin %d m yakınında iniş başlatılacak";
	/** %d: the distance to home, then the radius (m). */
	public static final String ALARM_FAR = " · İHA evden %d m uzakta, otopilotun batarya korumasına bırakıldı; "
			+ "evin %d m yakınına girince iniş başlatılacak";
	public static final String ALARM_NO_HOME = " · İHA'nın home noktası ya da konumu bilinmiyor; otomatik iniş "
			+ "gönderilmedi";
	public static final String ALARM_SENT_BEFORE = " · Otomatik iniş bu uçuşta zaten gönderilmişti; tekrar "
			+ "gönderilmedi";

	/** How far back an automatic LAND counts for a drone without any TAKEOFF in the commands. */
	static final Duration FLIGHT_MEMORY = Duration.ofHours(2);
	static final String RTL_MODE = "RTL";

	private static final Set<FlightPhase> IN_THE_AIR = EnumSet.of(FlightPhase.AIRBORNE, FlightPhase.TAKING_OFF);
	private static final Set<CommandType> TAKEOFF = EnumSet.of(CommandType.TAKEOFF);
	/** Mean Earth radius (m). */
	private static final double EARTH_RADIUS_M = 6_371_008.8;

	private final SafetyProperties properties;
	private final DroneLiveStateService liveStateService;
	private final FlightPhaseResolver phaseResolver;
	private final LandingService landingService;
	private final CommandRepository commandRepository;
	private final CommandService commandService;
	private final AlarmService alarmService;
	private final Clock clock;

	/** droneId -> the alarm of a drone far from home, watched until it comes near. */
	private final Map<Integer, Long> watched = new ConcurrentHashMap<>();
	/** The alarms handled in this run: an alarm that goes to WARNING and back to CRITICAL is handled once. */
	private final Set<Long> handled = ConcurrentHashMap.newKeySet();

	public CriticalBatteryLanding(SafetyProperties properties, DroneLiveStateService liveStateService,
			FlightPhaseResolver phaseResolver, LandingService landingService, CommandRepository commandRepository,
			CommandService commandService, AlarmService alarmService, Clock clock) {
		this.properties = properties;
		this.liveStateService = liveStateService;
		this.phaseResolver = phaseResolver;
		this.landingService = landingService;
		this.commandRepository = commandRepository;
		this.commandService = commandService;
		this.alarmService = alarmService;
		this.clock = clock;
	}

	@EventListener
	public synchronized void onAlarm(AlarmService.AlarmRaisedEvent event) {
		AlarmDto alarm = event.alarm();
		if (!properties.autoLandOnCriticalBattery() || alarm.type() != AlarmType.LOW_BATTERY
				|| alarm.severity() != AlarmSeverity.CRITICAL || alarm.clearedAt() != null
				|| handled.contains(alarm.id())) {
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
		if (phase == FlightPhase.LANDING) {
			log.info("Critical battery of drone {}: it is landing already, nothing sent", droneId);
			alarmService.appendMessage(alarm.id(), ALARM_ALREADY_LANDING);
			return;
		}
		if (landSentThisFlight(droneId)) {
			log.info("Critical battery of drone {}: an automatic LAND was sent in this flight already", droneId);
			alarmService.appendMessage(alarm.id(), ALARM_SENT_BEFORE);
			return;
		}
		Double distance = distanceToHome(state.get());
		if (distance == null) {
			log.warn("Critical battery of drone {}: its home or position is unknown, no automatic LAND", droneId);
			alarmService.appendMessage(alarm.id(), ALARM_NO_HOME);
			return;
		}
		if (distance <= properties.autoLandRadiusM()) {
			land(droneId, alarm.id(), ALARM_LAND_SENT);
			return;
		}
		watched.put(droneId, alarm.id());
		int radius = (int) Math.round(properties.autoLandRadiusM());
		boolean returning = state.get().message().status() != null
				&& RTL_MODE.equals(state.get().message().status().mode());
		log.info("Critical battery of drone {}: {} m from home{}, LAND once it is within {} m", droneId,
				Math.round(distance), returning ? " and returning" : "", radius);
		alarmService.appendMessage(alarm.id(), returning ? ALARM_RETURNING.formatted(radius)
				: ALARM_FAR.formatted(Math.round(distance), radius));
	}

	/** The watch ends when the battery alarm clears (e.g. the battery was reset). */
	@EventListener
	public synchronized void onAlarmCleared(AlarmService.AlarmClearedEvent event) {
		Long alarmId = event.alarm().id();
		watched.entrySet().removeIf(entry -> entry.getValue().equals(alarmId));
	}

	/** Follows the drones far from home: LAND once one is within the radius; stops when it lands by itself. */
	@Scheduled(fixedRateString = "${otonom.safety.auto-land-check-interval:1s}")
	public synchronized void checkWatched() {
		for (Map.Entry<Integer, Long> entry : Map.copyOf(watched).entrySet()) {
			int droneId = entry.getKey();
			long alarmId = entry.getValue();
			try {
				check(droneId, alarmId);
			} catch (RuntimeException e) {
				log.warn("Critical battery watch of drone {} failed: {}", droneId, e.toString());
			}
		}
	}

	private void check(int droneId, long alarmId) {
		Optional<DroneLiveState> state = liveStateService.find(droneId);
		if (state.isEmpty() || state.get().linkStatus() != LinkStatus.ONLINE) {
			return; // no current position; LAND could not be sent anyway
		}
		FlightPhase phase = phaseResolver.resolve(state.get());
		if (phase == FlightPhase.LANDING) {
			watched.remove(droneId);
			log.info("Critical battery of drone {}: it started landing by itself, nothing sent", droneId);
			alarmService.appendMessage(alarmId, ALARM_STARTED_LANDING);
			return;
		}
		if (!IN_THE_AIR.contains(phase)) {
			watched.remove(droneId);
			return;
		}
		Double distance = distanceToHome(state.get());
		if (distance != null && distance <= properties.autoLandRadiusM()) {
			watched.remove(droneId);
			land(droneId, alarmId, ALARM_LAND_SENT_ON_ARRIVAL);
		}
	}

	/** Sends the one LAND; a failure is written to the alarm and not tried again. */
	private void land(int droneId, long alarmId, String sent) {
		try {
			CommandDto command = commandService.issue(droneId, CommandType.LAND, null, COMMAND_NOTE);
			log.warn("Critical battery of drone {}: automatic LAND sent ({})", droneId, command.id());
			alarmService.appendMessage(alarmId, sent);
		} catch (RuntimeException e) {
			log.error("Critical battery of drone {}: automatic LAND could not be sent: {}", droneId, e.toString());
			alarmService.appendMessage(alarmId, ALARM_LAND_FAILED + e.getMessage());
		}
	}

	/** An automatic LAND went to the drone since its last TAKEOFF (or, without one, within FLIGHT_MEMORY). */
	private boolean landSentThisFlight(int droneId) {
		return sentThisFlight(commandRepository, clock, droneId, CommandType.LAND, COMMAND_NOTE);
	}

	/**
	 * A command of this type whose note starts with notePrefix went to the drone since its last TAKEOFF (or,
	 * without one, within FLIGHT_MEMORY). Shared with BingoReturn.
	 */
	static boolean sentThisFlight(CommandRepository commandRepository, Clock clock, int droneId, CommandType type,
			String notePrefix) {
		Instant since = commandRepository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(droneId, TAKEOFF)
				.map(CommandEntity::getIssuedAt)
				.orElse(clock.instant().minus(FLIGHT_MEMORY));
		return commandRepository.existsByDroneIdAndTypeAndNoteStartingWithAndIssuedAtGreaterThanEqual(droneId,
				type, notePrefix, since);
	}

	/** Metres from the drone to its home (LandingService#home), or null when either is unknown. */
	private Double distanceToHome(DroneLiveState state) {
		TelemetryMessageDto.Position position = state.message().position();
		if (position == null || position.lat() == null || position.lon() == null) {
			return null;
		}
		return landingService.home(state)
				.map(home -> distance(position.lat(), position.lon(), home))
				.orElse(null);
	}

	private static double distance(double lat, double lon, LandingPlan home) {
		double dLat = Math.toRadians(home.homeLat() - lat);
		double dLon = Math.toRadians(home.homeLon() - lon);
		double h = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(Math.toRadians(lat))
				* Math.cos(Math.toRadians(home.homeLat())) * Math.pow(Math.sin(dLon / 2), 2);
		return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
	}

}
