package com.otonomc3.core.operation.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.otonomc3.core.conflict.dto.CommandConflictDto;
import com.otonomc3.core.conflict.service.CommandConflictChecker;
import com.otonomc3.core.mission.dto.MissionDto;
import com.otonomc3.core.mission.service.MissionService;
import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDto;
import org.springframework.stereotype.Service;

/**
 * The check before an operation start (docs/design/carpisma-uyarisi.md, section 3.7): the target of every drone of
 * the operation that gets a mission (the last waypoint of an open one) against the other airborne drones and the
 * targets of the operation's drones before it. Drones with a looped mission have no target and are not compared as
 * airborne either (the start replaces what they fly); spare drones without a mission are.
 */
@Service
public class OperationConflictService {

	private final OperationService operationService;
	private final MissionService missionService;
	private final CommandConflictChecker checker;

	public OperationConflictService(OperationService operationService, MissionService missionService,
			CommandConflictChecker checker) {
		this.operationService = operationService;
		this.missionService = missionService;
		this.checker = checker;
	}

	/** @throws OperationNotFoundException when there is no such operation */
	public List<CommandConflictDto> conflicts(long id) {
		OperationDto operation = operationService.find(id);
		List<CommandConflictChecker.Target> targets = new ArrayList<>();
		Set<Integer> started = new HashSet<>();
		for (OperationDroneDto drone : operation.drones()) {
			if (drone.missionId() == null) {
				continue;
			}
			started.add(drone.droneId());
			MissionDto mission = missionService.find(drone.missionId());
			checker.missionTarget(drone.droneId(), mission.waypoints(), mission.loop()).ifPresent(targets::add);
		}
		return checker.check(targets, started);
	}

}
