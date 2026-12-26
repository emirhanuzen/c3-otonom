package com.otonomc3.core.command.service;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import com.otonomc3.core.command.dto.CommandAvailabilityDto;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;

/**
 * The one table of which command a drone can take in which {@link FlightPhase}. The card's buttons
 * (DroneStateResponseDto.availableCommands) and the core's 409 checks (CommandValidator.checkAllowed)
 * both come from {@link #availability}.
 *
 * <pre>
 *                    GROUND_SAFE  GROUND_ARMED  TAKING_OFF  AIRBORNE  LANDING  UNKNOWN
 * TAKEOFF                 x            x            -           -         -        -
 * LOITER, GOTO,
 * RESUME_MISSION          -            -            -           x         -        -
 * LAND                    -            -            -           x         -        -
 * ROUTE, MISSION_UPLOAD   -            -            x           x         -        -
 * DISARM                  -            x (*)        -           -         -        -
 * RTL                     - (API ok)   - (API ok)   x           x         x        x
 * FENCE_UPLOAD            x            x            x           x         x        x
 * FAULT_*                 x when otonom.sim.enabled
 * </pre>
 * (*) not while still moving or high: ground speed at or above {@link CommandValidator#DISARM_MAX_GROUND_SPEED}
 * or height at or above {@link CommandValidator#DISARM_MAX_ALT_REL}.
 *
 * <p>ROUTE and MISSION_UPLOAD (no buttons; the mission launch uploads its mission once the takeoff has
 * climbed) are also allowed while taking off. UNKNOWN stays on the safe side: only RTL and FENCE_UPLOAD
 * (and the FAULT_* types with the simulation on) are allowed, every other type is refused with
 * {@link #PHASE_UNKNOWN}. RTL on the ground is disabled on the card (it would do nothing) but the API
 * still takes it ({@link #API_EXEMPT}); so are FENCE_UPLOAD and the FAULT_* types. A drone whose link is
 * not ONLINE takes nothing but FAULT_LINK_DROP_OFF ({@link #LINK_EXEMPT}).
 */
public final class CommandRules {

	public static final String ON_GROUND = DroneOnGroundException.MESSAGE;
	public static final String ALREADY_AIRBORNE = DroneInFlightException.ALREADY_AIRBORNE;
	public static final String DISARM_IN_FLIGHT = DroneInFlightException.DISARM_IN_FLIGHT;
	public static final String TAKING_OFF = "Kalkış sürüyor, İHA görev irtifasına çıkmadı";
	public static final String LANDING = "İHA iniş yapıyor";
	public static final String ALREADY_LANDING = "İniş zaten sürüyor";
	public static final String DISARMED = "Motorlar zaten kapalı";
	public static final String RTL_ON_GROUND = "İHA yerde";
	public static final String SIM_DISABLED = "Simülasyon kapalı";
	public static final String NOT_ONLINE = "Bağlantı yok, komut gönderilemez";
	public static final String PHASE_UNKNOWN = "İHA'nın uçuş durumu bilinmiyor";

	/** Refused on the card but still taken by the API in every phase. */
	public static final Set<CommandType> API_EXEMPT = apiExempt();

	/**
	 * Taken whatever the link status: FAULT_LINK_DROP_OFF ends the drop that made the drone STALE or LOST
	 * (the adapter still reads its commands while it does not publish the telemetry).
	 */
	public static final Set<CommandType> LINK_EXEMPT = EnumSet.of(CommandType.FAULT_LINK_DROP_OFF);

	private static final Set<CommandType> AIRBORNE_ONLY = EnumSet.of(CommandType.LOITER, CommandType.GOTO,
			CommandType.RESUME_MISSION, CommandType.LAND);
	private static final Set<CommandType> UPLOADS = EnumSet.of(CommandType.ROUTE, CommandType.MISSION_UPLOAD);

	private CommandRules() {
	}

	/** RTL, FENCE_UPLOAD and every FAULT_* type. */
	private static Set<CommandType> apiExempt() {
		Set<CommandType> exempt = EnumSet.of(CommandType.RTL, CommandType.FENCE_UPLOAD);
		for (CommandType type : CommandType.values()) {
			if (type.isSimFault()) {
				exempt.add(type);
			}
		}
		return exempt;
	}

	/** Every command type's availability for a drone in this phase and link state. */
	public static Map<CommandType, CommandAvailabilityDto> availability(FlightPhase phase, LinkStatus linkStatus,
			TelemetryMessageDto message, boolean simEnabled) {
		Map<CommandType, CommandAvailabilityDto> result = new EnumMap<>(CommandType.class);
		for (CommandType type : CommandType.values()) {
			result.put(type, linkStatus != LinkStatus.ONLINE && !LINK_EXEMPT.contains(type)
					? CommandAvailabilityDto.disabled(NOT_ONLINE)
					: availability(type, phase, message, simEnabled));
		}
		return result;
	}

	/** Whether the type can be given in this phase (the link is not looked at). */
	public static CommandAvailabilityDto availability(CommandType type, FlightPhase phase, TelemetryMessageDto message,
			boolean simEnabled) {
		if (type.isSimFault()) {
			return simEnabled ? CommandAvailabilityDto.ENABLED : CommandAvailabilityDto.disabled(SIM_DISABLED);
		}
		if (type == CommandType.FENCE_UPLOAD) {
			return CommandAvailabilityDto.ENABLED;
		}
		if (phase == FlightPhase.UNKNOWN) {
			return type == CommandType.RTL ? CommandAvailabilityDto.ENABLED
					: CommandAvailabilityDto.disabled(PHASE_UNKNOWN);
		}
		String reason = switch (type) {
			case TAKEOFF -> switch (phase) {
				case GROUND_SAFE, GROUND_ARMED -> null;
				case TAKING_OFF -> "Kalkış zaten sürüyor";
				case LANDING -> LANDING;
				default -> ALREADY_AIRBORNE;
			};
			case LOITER, GOTO, RESUME_MISSION, LAND -> switch (phase) {
				case AIRBORNE -> null;
				case TAKING_OFF -> TAKING_OFF;
				case LANDING -> type == CommandType.LAND ? ALREADY_LANDING : LANDING;
				default -> ON_GROUND;
			};
			case ROUTE, MISSION_UPLOAD -> switch (phase) {
				case AIRBORNE, TAKING_OFF -> null;
				case LANDING -> LANDING;
				default -> ON_GROUND;
			};
			case DISARM -> switch (phase) {
				case GROUND_ARMED -> stillMoving(message) ? DISARM_IN_FLIGHT : null;
				case GROUND_SAFE -> DISARMED;
				default -> DISARM_IN_FLIGHT;
			};
			case RTL -> phase.onGround() ? RTL_ON_GROUND : null;
			default -> null;
		};
		return reason == null ? CommandAvailabilityDto.ENABLED : CommandAvailabilityDto.disabled(reason);
	}

	/** The types that only make sense in the air (for the 409 of a drone on the ground). */
	static boolean needsFlight(CommandType type) {
		return AIRBORNE_ONLY.contains(type) || UPLOADS.contains(type);
	}

	/** Rolling at DISARM_MAX_GROUND_SPEED or more, or DISARM_MAX_ALT_REL or more above the ground. */
	private static boolean stillMoving(TelemetryMessageDto message) {
		if (message == null) {
			return false;
		}
		Double height = FlightPhaseResolver.height(message);
		Double groundSpeed = message.velocity() == null ? null : message.velocity().groundSpeed();
		return (height != null && height >= CommandValidator.DISARM_MAX_ALT_REL)
				|| (groundSpeed != null && groundSpeed >= CommandValidator.DISARM_MAX_GROUND_SPEED);
	}

}
