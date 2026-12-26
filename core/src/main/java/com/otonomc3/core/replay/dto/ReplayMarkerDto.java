package com.otonomc3.core.replay.dto;

import java.time.Instant;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import io.swagger.v3.oas.annotations.media.Schema;

public record ReplayMarkerDto(
		@Schema(description = "Olayın anı (tekrarın penceresine kırpılmış)") Instant at,
		@Schema(description = "ALARM_RAISED, ALARM_ESCALATED, ALARM_ACKNOWLEDGED, ALARM_CLEARED, ALARM (türü okunamayan "
				+ "alarm olayı), STARTED, PAUSED, RESUMED, COMPLETED, ABORTED") ReplayMarkerType type,
		@Schema(description = "Alarmın o anki seviyesi (WARNING, CRITICAL); alarm dışı işaretlerde, onay ve kapanmada null")
		AlarmSeverity severity,
		@Schema(description = "Olayın İHA'sı; operasyonun bütünüyle ilgili olayda null", example = "3") Integer droneId,
		@Schema(description = "İki İHA'lık alarmda öbür İHA; yoksa null", example = "4") Integer peerDroneId,
		@Schema(description = "Alarmın kimliği; alarm dışı işaretlerde null", example = "12001") Long alarmId,
		@Schema(description = "Alarmın tipi; alarm dışı işaretlerde ya da alarm bulunamazsa null") AlarmType alarmType,
		@Schema(description = "Olay günlüğündeki Türkçe özet") String summary) {
}
