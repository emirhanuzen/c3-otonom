package com.otonomc3.core.bingo.dto;

import com.otonomc3.core.bingo.service.ReturnEstimate;
import io.swagger.v3.oas.annotations.media.Schema;

/** The battery a drone in the air needs to fly home and land (the card's "Dönüş: %X"). */
@Schema(description = "Eve dönüp inmek için gereken batarya (bingo tahmini)")
public record ReturnBatteryDto(
		@Schema(description = "Eve dönüş ve iniş için gereken batarya yüzdesi (yukarı yuvarlanmış)", example = "18")
		int requiredPercent,
		@Schema(description = "NORMAL; WARNING: kalan, gerekenin otonom.bingo.warn-factor katının altında (bingo "
				+ "yaklaşıyor); CRITICAL: kalan gerekene eşit ya da altında", example = "NORMAL")
		ReturnEstimate.Level level,
		@Schema(description = "Eve düz çizgi uzaklığı (m)", example = "4200") double distanceM,
		@Schema(description = "Kullanılan tüketim (%/dk)", example = "6.0") double consumptionPerMin,
		@Schema(description = "true: tüketim bu uçuşta ölçüldü; false: ayardaki varsayılan kullanıldı")
		boolean consumptionMeasured,
		@Schema(description = "true: gereken batarya, kalanı otonom.bingo.unreachable-margin-percent puandan fazla "
				+ "aşıyor; İHA eve ulaşamaz (level de CRITICAL'dir). Kalan bilinmiyorsa false")
		boolean unreachable,
		@Schema(description = "Yalnız unreachable iken: eve giderken tahmini düşme noktası. Ulaşılabilirken, ya da "
				+ "batarya ve süzülme eve yetiyorsa null. Sonradan eklendi; bilmeyen istemciler etkilenmez")
		ImpactPointDto impactPoint) {

	/** Without the impact point (none). */
	public ReturnBatteryDto(int requiredPercent, ReturnEstimate.Level level, double distanceM,
			double consumptionPerMin, boolean consumptionMeasured, boolean unreachable) {
		this(requiredPercent, level, distanceM, consumptionPerMin, consumptionMeasured, unreachable, null);
	}

	public static ReturnBatteryDto of(ReturnEstimate estimate) {
		return new ReturnBatteryDto(estimate.requiredPercent(), estimate.level(),
				Math.round(estimate.distanceM()), Math.round(estimate.consumptionPerMin() * 10) / 10.0,
				estimate.consumptionMeasured(), estimate.unreachable(),
				estimate.impactPoint() == null ? null : ImpactPointDto.of(estimate.impactPoint()));
	}

}
