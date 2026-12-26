package com.otonomc3.core.operation.dto;

import java.util.Map;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;

/** Optional body of POST /api/operations/{id}/start. */
@Schema(description = "Operasyon başlatma isteği (isteğe bağlı gövde)")
public record OperationStartRequestDto(
		@Schema(description = "İHA kimliği -> bu başlatmada görevinin bütün noktaları kaç metre yükseltilsin (en çok "
				+ "500 m'ye); kayıtlı görevler değişmez. Komut öncesi çakışma uyarısındaki \"+30 m irtifayla gönder\" "
				+ "bunu kullanır. Sonradan eklendi; yoksa hiçbiri yükseltilmez", example = "{\"2\": 30}")
		Map<Integer, @DecimalMin("0") @DecimalMax("100") Double> altOffsetsM) {

	/** The offset of this drone's mission, m (0 when none was given). */
	public double offsetM(int droneId) {
		Double offset = altOffsetsM == null ? null : altOffsetsM.get(droneId);
		return offset == null ? 0 : offset;
	}

}
