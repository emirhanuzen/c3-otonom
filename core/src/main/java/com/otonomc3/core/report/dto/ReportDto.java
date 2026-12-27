package com.otonomc3.core.report.dto;

import java.time.Instant;
import java.util.List;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.operation.dto.OperationApprovalDto;
import com.otonomc3.core.operation.service.OperationEventSeverity;
import com.otonomc3.core.operation.service.OperationStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** The report of an ended operation (GET /api/operations/{id}/report). */
public record ReportDto(long operationId, String name, String objective, OperationStatus status, Instant startedAt,
		Instant endedAt, long durationSeconds, long pausedSeconds, Instant plannedStartAt, boolean autoStart,
		OperationApprovalDto approval, List<Drone> drones, List<AlarmCount> alarms, List<Command> commands,
		@Schema(description = "Durum değişiklikleri, İHA katılım ve ayrılmaları, notlar; eskiden yeniye")
		List<Entry> timeline) {

	/** A value is null when the telemetry of the drone never held it. */
	public record Drone(int droneId,
			@Schema(description = "1 Hz örneklerden yatay uçuş yolu, m; 10 sn'den uzun boşluklar katılmaz") Double distanceM,
			Double maxAltRelM, Double maxAltMslM, Integer batteryStartPercent, Integer batteryEndPercent,
			@Schema(description = "Başlangıç eksi bitiş (katılım aralıklarının toplamı), en az 0")
			Integer batteryUsedPercent) {
	}

	/** The alarms in the operation's log, by type and the highest severity they had. */
	public record AlarmCount(AlarmType type, @Schema(description = "Alarmın ulaştığı en yüksek seviye") AlarmSeverity severity,
			long count) {
	}

	public record Command(Instant at, int droneId, CommandType type,
			@Schema(description = "Türkçe sonuç") String status, String detail,
			@Schema(description = "Komutu veren kullanıcı; core kendisi verdiyse null") String issuedBy) {
	}

	public record Entry(Instant at, OperationEventSeverity severity, String summary,
			@Schema(description = "Yapan kullanıcı; yoksa null") String actor) {
	}

}
