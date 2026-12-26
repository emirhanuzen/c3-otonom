package com.otonomc3.core.operation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.alarm.service.AlarmService;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.service.CommandCompletedEvent;
import com.otonomc3.core.command.service.CommandIssuedEvent;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.conflict.service.ConflictService;
import com.otonomc3.core.operation.persistence.OperationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Which commands the recorder writes: the core's own upkeep (issuedBy SYSTEM, the fence sync) only when
 * it fails; the operator's and the operations' commands as before. The end-to-end log against PostGIS is
 * OperationEventLogTest.
 */
@ExtendWith(MockitoExtension.class)
class OperationEventRecorderTest {

	private static final int DRONE = 3;
	private static final long OPERATION = 286;
	private static final Instant T0 = Instant.parse("2026-12-22T13:20:00Z");

	@Mock
	private OperationEventService events;

	@Mock
	private OperationBroadcaster broadcaster;

	@Mock
	private OperationRepository operations;

	private OperationEventRecorder recorder;

	@BeforeEach
	void setUp() {
		recorder = new OperationEventRecorder(events, broadcaster, operations);
		lenient().when(events.runningOperationOf(DRONE)).thenReturn(Optional.of(OPERATION));
		lenient().when(events.operationOf(any())).thenReturn(Optional.empty());
	}

	@Test
	void anUpkeepCommandAndItsAcceptanceAreNotWritten() {
		CommandDto fence = command(CommandType.FENCE_UPLOAD, CommandService.SYSTEM, CommandStatus.PENDING, null);

		recorder.onCommandIssued(new CommandIssuedEvent(fence));
		recorder.onCommandCompleted(new CommandCompletedEvent(
				completed(fence, CommandStatus.ACCEPTED, "fence abc: 8 polygon(s) with 81 vertices uploaded")));

		verify(events, never()).add(anyLong(), any(), any(), any(), any(), any());
		verify(broadcaster, never()).send(any());
	}

	@ParameterizedTest
	@EnumSource(value = CommandStatus.class, names = { "REJECTED", "FAILED", "EXPIRED", "TIMEOUT" })
	void anUpkeepCommandThatFailsIsWrittenAsAnError(CommandStatus status) {
		CommandDto fence = command(CommandType.FENCE_UPLOAD, CommandService.SYSTEM, CommandStatus.PENDING, null);

		recorder.onCommandIssued(new CommandIssuedEvent(fence));
		recorder.onCommandCompleted(new CommandCompletedEvent(completed(fence, status, "no MISSION_ACK within 5.0 s")));

		ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
		verify(events).add(eq(OPERATION), eq(OperationEventType.COMMAND_RESULT), eq(OperationEventSeverity.ERROR),
				eq(DRONE), eq(fence.id().toString()), summary.capture());
		assertThat(summary.getValue()).startsWith("IHA-3: Otopilot bölgeleri ");
		verify(events, never()).add(anyLong(), eq(OperationEventType.COMMAND), any(), any(), any(), any());
	}

	@Test
	void aFailedUpkeepCommandOfADroneInNoRunningOperationIsNotWritten() {
		when(events.runningOperationOf(DRONE)).thenReturn(Optional.empty());
		CommandDto fence = command(CommandType.FENCE_UPLOAD, CommandService.SYSTEM, CommandStatus.PENDING, null);

		recorder.onCommandCompleted(new CommandCompletedEvent(completed(fence, CommandStatus.TIMEOUT, "late")));

		verify(events, never()).add(anyLong(), any(), any(), any(), any(), any());
	}

	@Test
	void theOperatorsCommandsAreWrittenAsBeforeAnUploadOfFencesIncluded() {
		CommandDto loiter = command(CommandType.LOITER, null, CommandStatus.PENDING, null);
		CommandDto fence = command(CommandType.FENCE_UPLOAD, null, CommandStatus.PENDING, null);

		for (CommandDto command : new CommandDto[] { loiter, fence }) {
			recorder.onCommandIssued(new CommandIssuedEvent(command));
			recorder.onCommandCompleted(new CommandCompletedEvent(completed(command, CommandStatus.ACCEPTED, "ok")));
		}

		verify(events).add(OPERATION, OperationEventType.COMMAND, OperationEventSeverity.INFO, DRONE,
				loiter.id().toString(), "IHA-3: Bekle komutu verildi");
		verify(events).add(eq(OPERATION), eq(OperationEventType.COMMAND_RESULT), eq(OperationEventSeverity.INFO),
				eq(DRONE), eq(loiter.id().toString()), anyString());
		verify(events).add(OPERATION, OperationEventType.COMMAND, OperationEventSeverity.INFO, DRONE,
				fence.id().toString(), "IHA-3: Otopilot bölgeleri komutu verildi");
		verify(events).add(eq(OPERATION), eq(OperationEventType.COMMAND_RESULT), eq(OperationEventSeverity.INFO),
				eq(DRONE), eq(fence.id().toString()), anyString());
	}

	@Test
	void anOperationsOwnCommandIsWrittenAsBefore() throws Exception {
		CommandDto rtl = command(CommandType.RTL, null, CommandStatus.PENDING, "Operasyon iptal edildi: Yıldız");

		OperationCommandScope.call(OPERATION + 1, () -> {
			recorder.onCommandIssued(new CommandIssuedEvent(rtl));
			return null;
		});

		verify(events).add(OPERATION + 1, OperationEventType.COMMAND, OperationEventSeverity.INFO, DRONE,
				rtl.id().toString(), "IHA-3: Eve dön komutu verildi (Operasyon iptal edildi: Yıldız)");
		verify(events, never()).runningOperationOf(anyInt());
	}

	// --- Alarms about a pair of drones ---------------------------------------------------------

	private static AlarmDto pairAlarm(AlarmSeverity severity, Instant updatedAt, Instant clearedAt) {
		return new AlarmDto(41L, DRONE, DRONE + 1, AlarmType.COLLISION_RISK, severity, "18 sn içinde 35 m yatay", T0,
				updatedAt, clearedAt, null, null, clearedAt == null, false);
	}

	@Test
	void aPairInTwoOperationsIsWrittenInBoth() {
		when(events.runningOperationOf(DRONE)).thenReturn(Optional.of(OPERATION));
		when(events.runningOperationOf(DRONE + 1)).thenReturn(Optional.of(OPERATION + 1));

		recorder.onAlarmRaised(new AlarmService.AlarmRaisedEvent(pairAlarm(AlarmSeverity.WARNING, T0, null)));

		String summary = "IHA-3 ↔ IHA-4: Çarpışma riski oluştu: 18 sn içinde 35 m yatay";
		verify(events).add(OPERATION, OperationEventType.ALARM, OperationEventSeverity.INFO, DRONE, "41", summary);
		verify(events).add(OPERATION + 1, OperationEventType.ALARM, OperationEventSeverity.INFO, DRONE + 1, "41", summary);
	}

	@Test
	void aPairInOneOperationIsOneRowAndItsEscalationIsWrittenOnce() {
		when(events.runningOperationOf(anyInt())).thenReturn(Optional.of(OPERATION));

		recorder.onAlarmRaised(new AlarmService.AlarmRaisedEvent(pairAlarm(AlarmSeverity.CRITICAL, T0.plusSeconds(1), null)));
		recorder.onAlarmRaised(new AlarmService.AlarmRaisedEvent(pairAlarm(AlarmSeverity.CRITICAL, T0.plusSeconds(3), null)));

		verify(events).add(OPERATION, OperationEventType.ALARM, OperationEventSeverity.INFO, DRONE, "41",
				"IHA-3 ↔ IHA-4: Çarpışma riski kritik: 18 sn içinde 35 m yatay");
		verify(events, org.mockito.Mockito.times(1)).add(anyLong(), any(), any(), any(), any(), anyString());
	}

	@Test
	void aPairsClearingTellsTheClosestApproach() {
		ConflictService conflicts = org.mockito.Mockito.mock(ConflictService.class);
		OperationEventRecorder withConflicts = new OperationEventRecorder(events, broadcaster, operations, conflicts);
		when(events.runningOperationOf(anyInt())).thenReturn(Optional.of(OPERATION));
		when(conflicts.closestApproach(41L)).thenReturn(Optional.of(new ConflictService.ClosestApproach(41.4, 3.6)));

		withConflicts.onAlarmCleared(new AlarmService.AlarmClearedEvent(
				pairAlarm(AlarmSeverity.WARNING, T0, T0.plusSeconds(9))));

		verify(events).add(OPERATION, OperationEventType.ALARM, OperationEventSeverity.INFO, DRONE, "41",
				"IHA-3 ↔ IHA-4: Alarm kapandı (en yakın 41 m / 4 m): 18 sn içinde 35 m yatay");
	}

	private static CommandDto command(CommandType type, String issuedBy, CommandStatus status, String note) {
		return new CommandDto(UUID.randomUUID(), DRONE, type, Map.of(), status, null, T0, null, issuedBy, note);
	}

	private static CommandDto completed(CommandDto command, CommandStatus status, String detail) {
		return new CommandDto(command.id(), command.droneId(), command.type(), command.params(), status, detail,
				command.issuedAt(), T0.plusSeconds(1), command.issuedBy(), command.note());
	}

}
