package com.otonomc3.core.operation.dto;

import java.time.Instant;

import com.otonomc3.core.operation.service.OperationEventSeverity;
import com.otonomc3.core.operation.service.OperationEventType;
import io.swagger.v3.oas.annotations.media.Schema;

/** One line of an operation's log. */
@Schema(description = "Operasyon günlüğündeki bir olay")
public record OperationEventDto(
		@Schema(description = "Olayın kimliği", example = "42") Long id,
		@Schema(description = "Operasyonun kimliği", example = "1") Long operationId,
		@Schema(description = "Olayın core tarafından kaydedildiği an") Instant at,
		@Schema(description = "STATUS_CHANGED (durum değişti), DRONE_JOINED (İHA eklendi), DRONE_LEFT (İHA çıkarıldı), "
				+ "COMMAND (komut verildi), COMMAND_RESULT (komutun sonucu; refId yoksa komut gönderilmeyen İHA'nın "
				+ "sebebi), ALARM, NOTE (not)", example = "COMMAND_RESULT") OperationEventType type,
		@Schema(description = "INFO (olağan), WARN (komut ertelendi ya da İHA atlandı), ERROR (komut reddedildi, "
				+ "başarısız oldu, süresi doldu ya da zaman aşımına uğradı)", example = "INFO")
		OperationEventSeverity severity,
		@Schema(description = "İHA'nın kimliği; olay operasyonun bütünüyle ilgiliyse null", example = "2") Integer droneId,
		@Schema(description = "İHA'nın arayüzdeki adı; droneId null ise null", example = "IHA-2") String droneLabel,
		@Schema(description = "Komutun UUID'si ya da alarmın kimliği; yoksa null") String refId,
		@Schema(description = "Tek satır Türkçe açıklama", example = "IHA-2: Eve dön kabul edildi") String summary,
		@Schema(description = "Olayı yapan kullanıcı; core'un kendi yaptığı olayda ve komut sonucunda null", example = "ayse")
		String actor) {
}
