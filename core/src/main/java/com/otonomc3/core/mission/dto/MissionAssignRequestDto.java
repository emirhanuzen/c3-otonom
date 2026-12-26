package com.otonomc3.core.mission.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** Body of POST /api/missions/{id}/assign. */
public record MissionAssignRequestDto(
		@Schema(description = "Görevin atanacağı İHA", example = "1")
		@NotNull @Positive Integer droneId,
		@Schema(description = "İsteğe bağlı: bu gönderimde görevin bütün noktaları bu kadar metre yükseltilir (en çok "
				+ "500 m'ye); kayıtlı görev değişmez. Komut öncesi çakışma uyarısındaki \"+30 m irtifayla gönder\" bunu "
				+ "kullanır. Sonradan eklendi; yoksa 0", example = "30")
		@DecimalMin("0") @DecimalMax("100") Double altOffsetM) {

	public MissionAssignRequestDto(Integer droneId) {
		this(droneId, null);
	}

	/** The altitude offset to send the mission with, m (0 when none was given). */
	public double offsetM() {
		return altOffsetM == null ? 0 : altOffsetM;
	}

}
