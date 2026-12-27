package com.otonomc3.core.operation.dto;

import java.time.Instant;
import java.util.List;

import com.otonomc3.core.operation.service.OperationStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** A stored operation. */
@Schema(description = "Kayıtlı operasyon")
public record OperationDto(
		@Schema(description = "Operasyonun kimliği", example = "1") Long id,
		@Schema(description = "Operasyonun adı", example = "Şafak") String name,
		@Schema(description = "Kısa amaç açıklaması; yoksa null", example = "Kuzey hattının gözetlenmesi") String objective,
		@Schema(description = "PLANNED (planlandı), ONAY_BEKLIYOR, ONAYLANDI, ACTIVE (aktif), PAUSED (duraklatıldı), COMPLETED (tamamlandı), "
				+ "ABORTED (iptal edildi)", example = "PLANNED") OperationStatus status,
		@Schema(description = "Başlatıldığı an; başlatılmadıysa null") Instant startedAt,
		@Schema(description = "Tamamlandığı ya da iptal edildiği an; bitmediyse null") Instant endedAt,
		Instant createdAt,
		Instant updatedAt,
		@Schema(description = "Operasyondaki İHA'lar, kimliğe göre sıralı") List<OperationDroneDto> drones,
		OperationScheduleDto schedule,
		OperationApprovalDto approval) {
}
