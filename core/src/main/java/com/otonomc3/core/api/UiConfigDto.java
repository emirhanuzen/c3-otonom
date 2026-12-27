package com.otonomc3.core.api;

import io.swagger.v3.oas.annotations.media.Schema;

/** What the page needs to know before it opens the 3D view. {@link #toString()} leaves the token's value out. */
public record UiConfigDto(
		@Schema(description = "Cesium ion erişim token'ı (tarayıcı token'ı); ayarlanmamışsa null")
		String cesiumIonToken,
		@Schema(description = "3D arazinin kaynağı: ION (gerçek arazi) ya da FLAT (düz; token yok)")
		TerrainSource terrainSource,
		@Schema(description = "İHA'nın 3D modelle çizildiği en büyük kamera uzaklığı (m)", example = "3000")
		double modelMaxDistanceM,
		@Schema(description = "İHA'nın harita simgesiyle çizildiği en büyük kamera uzaklığı (m); ötesinde nokta",
				example = "30000")
		double iconMaxDistanceM,
		@Schema(description = "Çarpışma uyarısının koruma silindirleri ve bekleme dairesinin yarıçapı (otonom.conflict.*)")
		Conflict conflict) {

	public enum TerrainSource {
		ION, FLAT
	}

	/**
	 * The protection cylinders: horizontal radius and vertical half height, metres; and the radius of the circle a
	 * drone flies around its home and its target.
	 */
	public record Conflict(double warnHorizontalM, double warnVerticalM, double criticalHorizontalM,
			double criticalVerticalM, double loiterRadiusM) {
	}

	@Override
	public String toString() {
		return "UiConfigDto[cesiumIonToken=" + (cesiumIonToken == null ? "(none)" : "(set)") + ", terrainSource="
				+ terrainSource + ", modelMaxDistanceM=" + modelMaxDistanceM + ", iconMaxDistanceM=" + iconMaxDistanceM
				+ ", conflict=" + conflict + "]";
	}

}
