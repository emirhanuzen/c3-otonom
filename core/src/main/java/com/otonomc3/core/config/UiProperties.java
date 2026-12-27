package com.otonomc3.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the page's 3D view (docs/design/3d-gorunum.md, section 4), under {@code otonom.ui.*}. They reach the page
 * through GET /api/ui/config.
 *
 * @param cesiumIonToken    the Cesium ion access token (.env: CESIUM_ION_TOKEN) for terrain and satellite imagery; blank:
 *                          flat ground and OpenStreetMap. Never logged: {@link #toString()} leaves its value out
 * @param modelMaxDistanceM up to this distance from the camera a drone is drawn as the 3D aircraft model
 * @param iconMaxDistanceM  up to this distance as the map symbol, beyond it as a point; above modelMaxDistanceM
 */
@ConfigurationProperties("otonom.ui")
public record UiProperties(
		@DefaultValue("") String cesiumIonToken,
		@DefaultValue("3000") double modelMaxDistanceM,
		@DefaultValue("30000") double iconMaxDistanceM) {

	public UiProperties {
		cesiumIonToken = cesiumIonToken == null ? "" : cesiumIonToken.strip();
		if (!(modelMaxDistanceM > 0) || !(iconMaxDistanceM > modelMaxDistanceM)) {
			throw new IllegalArgumentException("otonom.ui.model-max-distance-m must be positive and less than "
					+ "icon-max-distance-m, were " + modelMaxDistanceM + " and " + iconMaxDistanceM);
		}
	}

	public boolean hasCesiumIonToken() {
		return !cesiumIonToken.isEmpty();
	}

	@Override
	public String toString() {
		return "UiProperties[cesiumIonToken=" + (hasCesiumIonToken() ? "(set)" : "(none)") + ", modelMaxDistanceM="
				+ modelMaxDistanceM + ", iconMaxDistanceM=" + iconMaxDistanceM + "]";
	}

}
