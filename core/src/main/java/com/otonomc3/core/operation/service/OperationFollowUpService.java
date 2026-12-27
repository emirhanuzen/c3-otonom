package com.otonomc3.core.operation.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.operation.persistence.OperationDroneKey;
import com.otonomc3.core.operation.persistence.OperationDroneRepository;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationRepository;
import com.otonomc3.core.security.CurrentUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Sends the LOITER or RTL of an operation that could not take effect at once, because the cancelled
 * mission launch of the drone had already sent a command that cannot be called back:
 * <ul>
 * <li>a MISSION_UPLOAD under way puts the drone in AUTO when it is done, and until then CommandRules
 * may refuse a LOITER (the drone is still in mode TAKEOFF);</li>
 * <li>a TAKEOFF sent to a drone still on the ground takes off all the same.</li>
 * </ul>
 *
 * <p>A follow-up is given up when the operation is no longer in the status it was made for, the drone
 * left the operation, another movement command went to the drone (an operator took over), the upload did
 * not succeed, or {@link #MAX_AGE} has passed. Follow-ups are kept in memory only.
 */
@Slf4j
@Service
public class OperationFollowUpService {

	/** As long as a launch waits for its takeoff. */
	static final Duration MAX_AGE = Duration.ofSeconds(120);
	/** A MISSION_UPLOAD with one of these results is not flown. A TIMEOUT says nothing about that. */
	private static final Set<CommandStatus> NOT_FLOWN = EnumSet.of(CommandStatus.REJECTED, CommandStatus.FAILED,
			CommandStatus.EXPIRED);

	private final OperationRepository operations;
	private final OperationDroneRepository members;
	private final CommandService commandService;
	private final DroneLiveStateService liveStateService;
	private final FlightPhaseResolver phaseResolver;
	private final DroneReturnCheck returnCheck;
	private final Clock clock;

	/** droneId -> its follow-up. Guarded by this. */
	private final Map<Integer, FollowUp> followUps = new HashMap<>();

	OperationFollowUpService(OperationRepository operations, OperationDroneRepository members,
			CommandService commandService, DroneLiveStateService liveStateService, FlightPhaseResolver phaseResolver,
			DroneReturnCheck returnCheck, Clock clock) {
		this.operations = operations;
		this.members = members;
		this.commandService = commandService;
		this.liveStateService = liveStateService;
		this.phaseResolver = phaseResolver;
		this.returnCheck = returnCheck;
		this.clock = clock;
	}

	/**
	 * @param status        the operation's status the command belongs to
	 * @param launchCommand the TAKEOFF or MISSION_UPLOAD the cancelled launch had sent
	 * @param newestCommand the newest movement command the operation knows of: launchCommand, or the RTL it
	 *                      sent right after it
	 */
	synchronized void add(int droneId, long operationId, OperationStatus status, CommandType command,
			UUID launchCommand, UUID newestCommand, String note) {
		followUps.put(droneId, new FollowUp(operationId, status, command, launchCommand, newestCommand, note,
				clock.instant().plus(MAX_AGE), CurrentUser.name()));
	}

	/** Called before an operation commands the drone again; waits for a follow-up that is being sent. */
	synchronized void forget(int droneId) {
		followUps.remove(droneId);
	}

	@Scheduled(fixedRateString = "${otonom.operation.follow-up-interval:1s}")
	public synchronized void tick() {
		followUps.entrySet().removeIf(entry -> {
			try {
				return isDone(entry.getKey(), entry.getValue());
			} catch (RuntimeException e) {
				// Tried again until the follow-up is too old.
				log.warn("Operation {}: {} of drone {} could not be sent yet: {}", entry.getValue().operationId(),
						entry.getValue().command(), entry.getKey(), e.toString());
				return false;
			}
		});
	}

	/** Sends the command when it is time to. */
	private boolean isDone(int droneId, FollowUp followUp) {
		if (clock.instant().isAfter(followUp.deadline())) {
			log.warn("Operation {}: {} of drone {} given up after {} s", followUp.operationId(), followUp.command(),
					droneId, MAX_AGE.toSeconds());
			return true;
		}
		OperationStatus status = operations.findById(followUp.operationId()).map(OperationEntity::getStatus).orElse(null);
		if (status != followUp.status()
				|| !members.existsById(new OperationDroneKey(followUp.operationId(), droneId))) {
			return true;
		}
		Optional<CommandEntity> newest = returnCheck.newestMovement(droneId);
		if (newest.isPresent() && !newest.get().getId().equals(followUp.newestCommand())) {
			log.info("Operation {}: drone {} got another command meanwhile, no {}", followUp.operationId(), droneId,
					followUp.command());
			return true;
		}
		CommandDto launchCommand = commandService.find(followUp.launchCommand());
		if (NOT_FLOWN.contains(launchCommand.status())) {
			return true;
		}
		if (launchCommand.type() == CommandType.MISSION_UPLOAD && launchCommand.status() == CommandStatus.PENDING) {
			return false;
		}
		if (newest.isPresent() && newest.get().getType() == CommandType.RTL
				&& newest.get().getStatus() == CommandStatus.PENDING) {
			// The RTL sent right after the upload: it may still expire at the adapter.
			return false;
		}
		DroneLiveState state = liveStateService.find(droneId).orElse(null);
		if (state == null || state.linkStatus() != LinkStatus.ONLINE) {
			return false;
		}
		FlightPhase phase = phaseResolver.resolve(state);
		if (phase == FlightPhase.LANDING || (!phase.onGround() && returnCheck.isReturning(droneId, state.message()))) {
			return true;
		}
		boolean ready = phase == FlightPhase.AIRBORNE
				|| (phase == FlightPhase.TAKING_OFF && followUp.command() == CommandType.RTL);
		if (!ready) {
			return false;
		}
		CommandDto sent = OperationCommandScope.call(followUp.operationId(),
				() -> CurrentUser.callAs(followUp.actor(),
						() -> commandService.issue(droneId, followUp.command(), null, followUp.note())));
		log.info("Operation {}: {} sent to drone {} after its cancelled launch ({})", followUp.operationId(),
				followUp.command(), droneId, sent.id());
		if (sent.status() == CommandStatus.FAILED) {
			// Not published; that command is the newest one now, so the next try has to expect it.
			followUps.replace(droneId, followUp.after(sent.id()));
			return false;
		}
		return true;
	}

	/** @param actor the user whose change of the operation it belongs to, or null */
	private record FollowUp(long operationId, OperationStatus status, CommandType command, UUID launchCommand,
			UUID newestCommand, String note, Instant deadline, String actor) {

		FollowUp after(UUID command) {
			return new FollowUp(operationId, status, this.command, launchCommand, command, note, deadline, actor);
		}

	}

}
