package com.otonomc3.core.replay.dto;

import java.time.Instant;
import java.util.List;

import com.otonomc3.core.operation.service.OperationStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** What the replay of one operation needs besides the tracks (GET /api/operations/{id}/replay). */
public record ReplayDto(
		@Schema(description = "Operasyonun kimliği", example = "1") long operationId,
		@Schema(description = "Operasyonun adı", example = "Şafak") String name,
		OperationStatus status,
		@Schema(description = "Tekrarın başlangıcı: operasyonun başlatıldığı an") Instant from,
		@Schema(description = "Tekrarın sonu: bittiği an; süren operasyonda şimdi eksi otonom.replay.live-margin") Instant to,
		@Schema(description = "Operasyon sürüyor mu (ACTIVE ya da PAUSED); sürüyorsa to zamanla ilerler") boolean ongoing,
		@Schema(description = "İzin verilen örnekleme hızları (Hz)") List<Double> allowedHz,
		@Schema(description = "Bir iz yanıtında en fazla örnek sayısı") int maxSamples,
		@Schema(description = "Operasyondaki İHA'lar ve operasyonda oldukları aralıklar") List<ReplayDroneDto> drones,
		@Schema(description = "Operasyonun duraklatıldığı aralıklar") List<ReplayIntervalDto> pauses,
		@Schema(description = "Zaman çubuğu işaretleri: alarmlar ve durum değişiklikleri, eskiden yeniye")
		List<ReplayMarkerDto> markers,
		@Schema(description = "İHA'ların uçtuğu planlı rotalar, kabul edilmiş komutlardan") List<ReplayRouteDto> routes,
		@Schema(description = "İHA'ların home'ları, RTL irtifaları ve değiştikleri anlar") List<ReplayHomeDto> homes,
		@Schema(description = "Tekrar aralığında var olmuş yasak bölgeler, sonradan silinenler dahil")
		List<ReplayZoneDto> zones) {
}
