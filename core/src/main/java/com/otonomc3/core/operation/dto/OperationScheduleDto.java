package com.otonomc3.core.operation.dto;

import java.time.Instant;
import java.util.List;

import com.otonomc3.core.operation.service.ScheduleState;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Saatli başlatma")
public record OperationScheduleDto(
		@Schema(description = "Planlanan başlangıç; yoksa null") Instant plannedStartAt,
		@Schema(description = "Başlatma penceresinin sonu (onayda belirlenir); yoksa null") Instant startDeadlineAt,
		@Schema(description = "Kontroller geçerse operatör onayı beklemeden başlar") boolean autoStart,
		@Schema(description = "WAITING (zamanı bekleniyor), READY (kontroller geçti), BLOCKED (kontrol geçmedi), "
				+ "MISSED (zamanı geçti); onaylı saatli operasyon değilse null") ScheduleState state,
		@Schema(description = "Geçmeyen uçuş öncesi kontroller") List<String> preflightFailures,
		@Schema(description = "Son kontrol sonucunun değiştiği an") Instant preflightAt) {
}
