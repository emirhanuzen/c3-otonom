package com.otonomc3.core.bingo.dto;

import com.otonomc3.core.bingo.service.ImpactPoint;
import io.swagger.v3.oas.annotations.media.Schema;

/** The estimated impact point of a drone that cannot make it home (ImpactPoint); only an estimate. */
@Schema(description = "Eve ulaşamayan İHA'nın TAHMİNİ düşme noktası: eve giden düz çizgide, kalan bataryanın "
		+ "götüreceği mesafe artı motor durduktan sonraki süzülme kadar ileride. Yalnız tahmindir; otomatik eylem yok")
public record ImpactPointDto(
		@Schema(description = "Tahmini düşme noktası enlemi", example = "38.6123456") double lat,
		@Schema(description = "Tahmini düşme noktası boylamı", example = "39.2812345") double lon,
		@Schema(description = "Belirsizlik yarıçapı (m, 10 m'ye yuvarlanmış); tüketim ölçülmemişse daha büyük",
				example = "300") double radiusM,
		@Schema(description = "true: tahmini nokta etkin bir yasak bölgenin içinde (PostGIS)") boolean insideZone,
		@Schema(description = "İçine düştüğü yasak bölgenin adı; insideZone false ise null",
				example = "Elazığ Havaalanı") String zoneName,
		@Schema(description = "İHA'dan tahmini noktaya mesafe (m): motorlu uçuş + süzülme", example = "2600")
		double distanceM,
		@Schema(description = "Tahmini noktaya varış süresi (sn), dönüş hızıyla", example = "130")
		double secondsToImpact) {

	public static ImpactPointDto of(ImpactPoint point) {
		return new ImpactPointDto(round7(point.lat()), round7(point.lon()), Math.round(point.radiusM() / 10) * 10.0,
				point.insideZone(), point.zoneName(), Math.round(point.distanceM()),
				Math.round(point.secondsToImpact()));
	}

	private static double round7(double value) {
		return Math.round(value * 1e7) / 1e7;
	}

}
