package com.otonomc3.core.mission.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Whether the battery covers the mission and the way home (MissionChecker#range), with the bingo estimate's
 * settings (otonom.bingo.*). A warning only: it never blocks the mission.
 *
 * @param distanceM        the drone to the first waypoint (with a drone), the mission (one lap of a loop) and
 *                         the way home
 * @param requiredPercent  the battery that takes, with the landing reserve and the safety margin
 * @param availablePercent the drone's battery, or 100 without a drone or with an unknown one
 * @param exceeds          requiredPercent is more than availablePercent
 * @param message          the warning shown to the operator when exceeds; null otherwise
 */
@Schema(description = "Görev + dönüşün batarya menziline sığıp sığmadığı (engellemez, uyarıdır)")
public record MissionRangeDto(
		@Schema(description = "Toplam uzunluk (m): İHA'dan 1. noktaya (İHA verildiyse), görev (döngüde bir tur) ve "
				+ "eve dönüş", example = "18400") double distanceM,
		@Schema(description = "Gereken batarya yüzdesi (iniş payı ve güvenlik payı dahil)", example = "62")
		int requiredPercent,
		@Schema(description = "İHA'nın bataryası; İHA verilmediyse ya da bilinmiyorsa 100", example = "55")
		int availablePercent,
		@Schema(description = "true: gereken, eldekinden fazla") boolean exceeds,
		@Schema(description = "exceeds iken operatöre gösterilen uyarı; değilse null",
				example = "Görev + dönüş batarya menzilini aşıyor: %62 gerekli, %55 var (18,4 km)")
		String message,
		@Schema(description = "Eve dönüş hesabında ev yerine görevin 1. noktası kullanıldı (İHA ya da evi "
				+ "bilinmiyor)") boolean homeAssumed) {
}
