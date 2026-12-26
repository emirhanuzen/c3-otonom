package com.otonomc3.core.spoofing.dto;

import java.util.List;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.spoofing.service.GpsSpoofSymptom;
import com.otonomc3.core.spoofing.service.GpsSpoofingAssessment;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The GPS spoofing symptoms that count on a drone at its last evaluation (GpsSpoofingDetector), for the badge and its
 * tooltip; the live drone state carries null while there is none.
 */
public record GpsSpoofingDto(
		@Schema(description = "WARNING: tek belirti (şüphe); CRITICAL: en az iki belirti (olası)", example = "CRITICAL")
		AlarmSeverity level,
		@Schema(description = "Başlık", example = "GPS sahteciliği olası")
		String title,
		@Schema(description = "Görülen belirtiler, değerleriyle")
		List<SymptomDto> symptoms) {

	public static GpsSpoofingDto of(GpsSpoofingAssessment assessment) {
		return new GpsSpoofingDto(assessment.level(), assessment.title(), assessment.findings().stream()
				.map(finding -> new SymptomDto(finding.symptom(), finding.text()))
				.toList());
	}

	public record SymptomDto(
			@Schema(description = "Belirtinin kodu", example = "POSITION_JUMP")
			GpsSpoofSymptom code,
			@Schema(description = "Belirti ve değerleri", example = "Konum sıçraması: 420 m / 1,0 sn (en fazla 83 m)")
			String text) {
	}

}
