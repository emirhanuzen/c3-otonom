package com.otonomc3.core.operation.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.DroneNotFoundException;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.mission.dto.MissionLaunchDto;
import com.otonomc3.core.mission.service.DroneMissionService;
import com.otonomc3.core.mission.service.MissionLaunchService;
import com.otonomc3.core.mission.service.MissionLaunchStatus;
import com.otonomc3.core.operation.dto.OperationChangeDto;
import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationDroneResultDto;
import com.otonomc3.core.operation.dto.OperationDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Changes an operation and then commands its drones.
 *
 * <pre>
 * start     the mission launch of every drone with a mission
 * pause     cancels running launches, LOITER to the drones in the air
 * resume    RESUME_MISSION to the drones in the air; the launch where the mission was not started yet
 * complete  RTL to the drones in the air (running launches cancelled), only when asked for
 * abort     cancels running launches, RTL to the drones in the air
 * </pre>
 *
 * <p>Every command goes through CommandService (or MissionLaunchService, which uses it), so CommandRules
 * applies; a drone's refusal is its result and does not stop the others. pause, resume, complete and abort
 * leave a drone alone that is on the ground, landing or already returning home ({@link DroneReturnCheck}).
 *
 * <p>OperationService commits the change in a transaction of its own before anything is sent; nothing
 * here may run inside a transaction. The changes are carried out one at a time, so the commands of a
 * resume never mix with those of the pause before it.
 *
 * <p>Each drone's result is published as an {@link OperationDroneResultEvent}, for the operation's log.
 */
@Slf4j
@Service
public class OperationCommandService {

	static final String ON_GROUND = "İHA yerde";
	static final String ON_GROUND_TAKEOFF_SENT = "İHA yerde; kalkış komutu gönderilmişti, kalkarsa görev yüklenmeyecek";
	static final String RTL_AFTER_TAKEOFF = "Kalkış komutu gönderilmişti; İHA kalkarsa eve döndürülecek";
	static final String LANDING = "İHA iniş yapıyor";
	static final String RETURNING = "İHA eve dönüyor";
	static final String NO_MISSION = "Operasyonda görevi yok";
	static final String UPLOAD_RUNNING = "Görev yüklemesi sürüyor; bitince İHA bekletilecek";
	static final String NO_RETURN_ASKED = "Eve dönüş istenmedi";
	static final String NOT_STARTED = "Operasyon henüz başlamadı";
	static final String PAUSED = "Operasyon duraklatılmış";
	static final String NEVER_SEEN = "İHA'dan hiç veri alınmadı";

	private static final Set<CommandType> UPLOAD = EnumSet.of(CommandType.MISSION_UPLOAD);

	private final OperationService operationService;
	private final OperationFollowUpService followUps;
	private final CommandService commandService;
	private final CommandRepository commandRepository;
	private final MissionLaunchService launchService;
	private final DroneMissionService droneMissions;
	private final DroneLiveStateService liveStateService;
	private final FlightPhaseResolver phaseResolver;
	private final DroneReturnCheck returnCheck;
	private final ApplicationEventPublisher eventPublisher;
	private final PreflightCheck preflight;

	OperationCommandService(OperationService operationService, OperationFollowUpService followUps,
			CommandService commandService, CommandRepository commandRepository, MissionLaunchService launchService,
			DroneMissionService droneMissions, DroneLiveStateService liveStateService,
			FlightPhaseResolver phaseResolver, DroneReturnCheck returnCheck,
			ApplicationEventPublisher eventPublisher, PreflightCheck preflight) {
		this.preflight = preflight;
		this.operationService = operationService;
		this.followUps = followUps;
		this.commandService = commandService;
		this.commandRepository = commandRepository;
		this.launchService = launchService;
		this.droneMissions = droneMissions;
		this.liveStateService = liveStateService;
		this.phaseResolver = phaseResolver;
		this.returnCheck = returnCheck;
		this.eventPublisher = eventPublisher;
	}

	public synchronized OperationChangeDto start(long id) {
		return start(id, Map.of());
	}

	/**
	 * As {@link #start(long)}, each drone's mission altOffsetsM.get(droneId) higher in this launch only (the "+30 m" of
	 * the check before a command).
	 */
	public synchronized OperationChangeDto start(long id, Map<Integer, Double> altOffsetsM) {
		preflight.requireReady(id);
		OperationDto operation = operationService.transition(id, OperationAction.START);
		return forEachDrone(operation, drone -> launch(drone, altOffsetsM.getOrDefault(drone.droneId(), 0.0)));
	}

	public synchronized OperationChangeDto pause(long id) {
		OperationDto operation = operationService.transition(id, OperationAction.PAUSE);
		return forEachDrone(operation, drone -> stop(operation, drone.droneId(), CommandType.LOITER,
				"Operasyon duraklatıldı"));
	}

	public synchronized OperationChangeDto resume(long id) {
		OperationDto operation = operationService.transition(id, OperationAction.RESUME);
		return forEachDrone(operation, drone -> resume(operation, drone));
	}

	/** @param returnHome false: no commands, and running launches go on */
	public synchronized OperationChangeDto complete(long id, boolean returnHome) {
		OperationDto operation = operationService.transition(id, OperationAction.COMPLETE);
		return forEachDrone(operation, drone -> returnHome
				? stop(operation, drone.droneId(), CommandType.RTL, "Operasyon tamamlandı, eve dönülüyor")
				: OperationDroneResultDto.skipped(drone.droneId(), NO_RETURN_ASKED));
	}

	public synchronized OperationChangeDto abort(long id) {
		OperationDto operation = operationService.transition(id, OperationAction.ABORT);
		return forEachDrone(operation, drone -> stop(operation, drone.droneId(), CommandType.RTL,
				"Operasyon iptal edildi"));
	}

	/** Adds the drone; in an ACTIVE operation its mission is launched. The only result is the drone's. */
	public synchronized OperationChangeDto addDrone(long id, OperationDroneRequestDto request) {
		OperationDto operation = operationService.addDrone(id, request);
		OperationDroneDto added = operation.drones().stream()
				.filter(drone -> drone.droneId().equals(request.droneId())).findFirst().orElseThrow();
		OperationDroneResultDto result = switch (operation.status()) {
			case ACTIVE -> guarded(operation, added, this::launch);
			case PAUSED -> OperationDroneResultDto.skipped(added.droneId(), PAUSED);
			default -> OperationDroneResultDto.skipped(added.droneId(), NOT_STARTED);
		};
		if (OperationRules.RUNNING.contains(operation.status())) {
			eventPublisher.publishEvent(new OperationDroneResultEvent(id, result));
		}
		return new OperationChangeDto(operation, List.of(result));
	}

	/**
	 * Takes the drone out. Nothing is sent to it: it goes on with what it does, but a launch that still
	 * runs for it is cancelled, since that would send it the operation's mission later.
	 */
	public synchronized void removeDrone(long id, int droneId) {
		OperationStatus status = operationService.removeDrone(id, droneId).status();
		if (status == OperationStatus.PLANNED) {
			return;
		}
		followUps.forget(droneId);
		launchService.cancel(droneId, "İHA operasyondan çıkarıldı");
	}

	// --- One drone -----------------------------------------------------------------------

	private OperationDroneResultDto launch(OperationDroneDto drone) {
		return launch(drone, 0);
	}

	private OperationDroneResultDto launch(OperationDroneDto drone, double altOffsetM) {
		int droneId = drone.droneId();
		if (drone.missionId() == null) {
			return OperationDroneResultDto.skipped(droneId, NO_MISSION);
		}
		MissionLaunchDto launch = altOffsetM == 0 ? launchService.launch(drone.missionId(), droneId)
				: launchService.launch(drone.missionId(), droneId, altOffsetM);
		CommandType command = launch.takeoffAlt() != null ? CommandType.TAKEOFF : CommandType.MISSION_UPLOAD;
		return launch.status() == MissionLaunchStatus.FAILED
				? OperationDroneResultDto.rejected(droneId, command, launch.reason())
				: OperationDroneResultDto.sent(droneId, command, launch.commandId());
	}

	/** Cancels the drone's launch and sends it LOITER or RTL. */
	private OperationDroneResultDto stop(OperationDto operation, int droneId, CommandType command, String reason) {
		String note = reason + ": " + operation.name();
		Optional<MissionLaunchService.CancelledLaunch> cancelled = launchService.cancel(droneId, reason);
		return stop(operation, droneId, command, note, cancelled.orElse(null)).withLaunchCancelled(cancelled.isPresent());
	}

	private OperationDroneResultDto stop(OperationDto operation, int droneId, CommandType command, String note,
			MissionLaunchService.CancelledLaunch cancelled) {
		boolean uploading = cancelled != null && cancelled.stoppedAt() == MissionLaunchStatus.UPLOADING;
		if (uploading) {
			if (command == CommandType.LOITER) {
				followUp(operation, droneId, command, cancelled.commandId(), cancelled.commandId(), note);
				return OperationDroneResultDto.deferred(droneId, command, UPLOAD_RUNNING);
			}
			// The RTL waits behind the upload at the adapter and may expire there, so it is followed up as well.
			OperationDroneResultDto result = issue(droneId, command, note);
			followUp(operation, droneId, command, cancelled.commandId(),
					result.commandId() == null ? cancelled.commandId() : result.commandId(), note);
			return result;
		}
		// Without a current telemetry the phase would be a guess; the command is refused with that reason.
		DroneLiveState state = online(droneId).orElse(null);
		if (state != null) {
			FlightPhase phase = phaseResolver.resolve(state);
			if (phase.onGround() && cancelled != null) {
				if (command == CommandType.RTL) {
					followUp(operation, droneId, command, cancelled.commandId(), cancelled.commandId(), note);
					return OperationDroneResultDto.deferred(droneId, command, RTL_AFTER_TAKEOFF);
				}
				return OperationDroneResultDto.skipped(droneId, ON_GROUND_TAKEOFF_SENT);
			}
			Optional<String> leaveAlone = leaveAlone(droneId, state, phase);
			if (leaveAlone.isPresent()) {
				return OperationDroneResultDto.skipped(droneId, leaveAlone.get());
			}
		}
		return issue(droneId, command, note);
	}

	private OperationDroneResultDto resume(OperationDto operation, OperationDroneDto drone) {
		int droneId = drone.droneId();
		if (drone.missionId() == null) {
			return OperationDroneResultDto.skipped(droneId, NO_MISSION);
		}
		DroneLiveState state = online(droneId).orElse(null);
		if (state != null) {
			Instant since = drone.joinedAt().isAfter(operation.startedAt()) ? drone.joinedAt() : operation.startedAt();
			FlightPhase phase = phaseResolver.resolve(state);
			if (phase.onGround() && !commandRepository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(droneId,
					UPLOAD, since)) {
				return launch(drone);
			}
			Optional<String> leaveAlone = leaveAlone(droneId, state, phase);
			if (leaveAlone.isPresent()) {
				return OperationDroneResultDto.skipped(droneId, leaveAlone.get());
			}
			// RESUME_MISSION flies the drone's last assigned mission; that must be the operation's.
			boolean started = droneMissions.find(droneId)
					.filter(assigned -> assigned.getMissionId().equals(drone.missionId())
							&& !assigned.getAssignedAt().isBefore(since))
					.isPresent();
			if (!started || phase == FlightPhase.TAKING_OFF) {
				return launch(drone);
			}
		}
		return issue(droneId, CommandType.RESUME_MISSION, "Operasyon devam ettirildi: " + operation.name());
	}

	/** Why the operation does not command the drone in this phase, or empty when it does. */
	private Optional<String> leaveAlone(int droneId, DroneLiveState state, FlightPhase phase) {
		if (phase.onGround()) {
			return Optional.of(ON_GROUND);
		}
		if (phase == FlightPhase.LANDING) {
			return Optional.of(LANDING);
		}
		return returnCheck.isReturning(droneId, state.message()) ? Optional.of(RETURNING) : Optional.empty();
	}

	// --- Helpers -------------------------------------------------------------------------

	private OperationChangeDto forEachDrone(OperationDto operation,
			Function<OperationDroneDto, OperationDroneResultDto> action) {
		List<OperationDroneResultDto> results = new ArrayList<>();
		for (OperationDroneDto drone : operation.drones()) {
			OperationDroneResultDto result = guarded(operation, drone, action);
			eventPublisher.publishEvent(new OperationDroneResultEvent(operation.id(), result));
			results.add(result);
		}
		return new OperationChangeDto(operation, List.copyOf(results));
	}

	/** Turns a refusal (or any other failure) into the drone's result. */
	private OperationDroneResultDto guarded(OperationDto operation, OperationDroneDto drone,
			Function<OperationDroneDto, OperationDroneResultDto> action) {
		int droneId = drone.droneId();
		try {
			followUps.forget(droneId);
			return OperationCommandScope.call(operation.id(), () -> action.apply(drone));
		} catch (RuntimeException e) {
			log.warn("Operation: drone {} could not be commanded: {}", droneId, e.toString());
			return OperationDroneResultDto.rejected(droneId, null, reason(e));
		}
	}

	private OperationDroneResultDto issue(int droneId, CommandType type, String note) {
		try {
			CommandDto command = commandService.issue(droneId, type, null, note);
			if (command.status() == CommandStatus.FAILED) {
				return OperationDroneResultDto.rejected(droneId, type,
						command.detailText() != null ? command.detailText() : command.detail());
			}
			return OperationDroneResultDto.sent(droneId, type, command.id());
		} catch (RuntimeException e) {
			log.warn("Operation: {} of drone {} refused: {}", type, droneId, e.toString());
			return OperationDroneResultDto.rejected(droneId, type, reason(e));
		}
	}

	private void followUp(OperationDto operation, int droneId, CommandType command, UUID launchCommand, UUID newest,
			String note) {
		followUps.add(droneId, operation.id(), operation.status(), command, launchCommand, newest, note);
	}

	private Optional<DroneLiveState> online(int droneId) {
		return liveStateService.find(droneId).filter(state -> state.linkStatus() == LinkStatus.ONLINE);
	}

	private static String reason(RuntimeException e) {
		return e instanceof DroneNotFoundException ? NEVER_SEEN : e.getMessage();
	}

}
