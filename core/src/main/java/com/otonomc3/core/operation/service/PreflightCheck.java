package com.otonomc3.core.operation.service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import com.otonomc3.core.alarm.persistence.AlarmEntity;
import com.otonomc3.core.alarm.persistence.AlarmRepository;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.config.OperationProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.mission.persistence.MissionRepository;
import com.otonomc3.core.operation.persistence.OperationDroneEntity;
import com.otonomc3.core.operation.persistence.OperationDroneRepository;
import com.otonomc3.core.operation.persistence.OperationRepository;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/**
 * The checks before a scheduled operation starts. Unlike an alarm rule, an unknown value does not pass: nobody
 * takes off on a battery or a GPS fix nobody knows. Every drone is checked, spares included; at least one has to
 * have a mission. The texts hold no measured values, so a result only changes when a check does.
 */
@Component
public class PreflightCheck {

	private static final int ALARM_LIMIT = 50;

	private final OperationRepository operations;
	private final OperationDroneRepository drones;
	private final MissionRepository missions;
	private final DroneLiveStateService liveStates;
	private final AlarmRepository alarms;
	private final OperationProperties properties;
	private final Clock clock;

	public PreflightCheck(OperationRepository operations, OperationDroneRepository drones,
			MissionRepository missions, DroneLiveStateService liveStates, AlarmRepository alarms,
			OperationProperties properties, Clock clock) {
		this.operations = operations;
		this.drones = drones;
		this.missions = missions;
		this.liveStates = liveStates;
		this.alarms = alarms;
		this.properties = properties;
		this.clock = clock;
	}

	/** The failed checks of the operation, in Turkish; empty: it may start. */
	public List<String> failures(long operationId) {
		List<OperationDroneEntity> members = drones.findByOperationIdOrderByDroneIdAsc(operationId);
		List<String> failures = new ArrayList<>();
		if (members.stream().noneMatch(m -> m.getMissionId() != null && missions.existsById(m.getMissionId()))) {
			failures.add("Görev atanmış İHA yok");
		}
		if (members.isEmpty()) {
			return failures;
		}
		drones.findBusy(members.stream().map(OperationDroneEntity::getDroneId).toList(), operationId,
				OperationRules.RUNNING)
				.forEach(busy -> failures.add(DroneLabel.of(busy.getDroneId()) + ": başka bir operasyonda (\""
						+ busy.getOperationName() + "\")"));
		members.forEach(member -> check(member.getDroneId(), failures));
		return failures;
	}

	/**
	 * Refuses the start of a scheduled operation whose time has come while a check fails; anything else is left to
	 * OperationService (a manual start of an unscheduled operation, or before the planned time, is the operator's call).
	 *
	 * @throws OperationStartRefusedException when a check fails
	 */
	public void requireReady(long operationId) {
		boolean due = operations.findById(operationId)
				.filter(o -> o.getStatus() == OperationStatus.ONAYLANDI && o.getPlannedStartAt() != null)
				.filter(o -> !clock.instant().isBefore(o.getPlannedStartAt()))
				.isPresent();
		if (!due) {
			return;
		}
		List<String> failures = failures(operationId);
		if (!failures.isEmpty()) {
			throw new OperationStartRefusedException(operationId,
					"Uçuş öncesi kontrol geçmedi: " + String.join("; ", failures));
		}
	}

	private void check(int droneId, List<String> failures) {
		String name = DroneLabel.of(droneId) + ": ";
		DroneLiveState state = liveStates.find(droneId).orElse(null);
		if (state == null || state.linkStatus() != LinkStatus.ONLINE) {
			failures.add(name + "çevrimdışı");
		} else {
			TelemetryMessageDto message = state.message();
			Integer battery = message.battery() == null ? null : message.battery().percent();
			if (battery == null) {
				failures.add(name + "batarya bilinmiyor");
			} else if (battery <= properties.minBatteryPercent()) {
				failures.add(name + "batarya %" + properties.minBatteryPercent() + " eşiğinin üstünde değil");
			}
			Integer fix = message.gps() == null ? null : message.gps().fixType();
			if (fix == null || fix < properties.minGpsFixType()) {
				failures.add(name + "GPS 3D fix yok");
			}
		}
		for (AlarmEntity alarm : alarms.findActiveOfDrone(droneId, Limit.of(ALARM_LIMIT))) {
			if (alarm.getType() == AlarmType.GPS_SPOOFING) {
				failures.add(name + "GPS sahteciliği alarmı var");
			} else if (alarm.getType() == AlarmType.COLLISION_RISK) {
				failures.add(name + "çarpışma riski alarmı var");
			} else if (alarm.getSeverity() == AlarmSeverity.CRITICAL) {
				failures.add(name + "kritik alarm var (" + alarm.getMessage() + ")");
			}
		}
	}

}
