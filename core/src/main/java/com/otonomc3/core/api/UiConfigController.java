package com.otonomc3.core.api;

import com.otonomc3.core.api.UiConfigDto.TerrainSource;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.config.UiProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Settings of the page. The Cesium ion token is a browser token: whoever opens the page can read it, so it is limited on
 * the ion side (scope, assets, allowed URLs; docs/design/3d-gorunum.md 4.5). It must not end up in a cache or a log.
 */
@Tag(name = "Arayüz", description = "Harita sayfasının ayarları.")
@RestController
public class UiConfigController {

	private final UiConfigDto config;

	public UiConfigController(UiProperties ui, ConflictProperties conflict) {
		this.config = new UiConfigDto(ui.hasCesiumIonToken() ? ui.cesiumIonToken() : null,
				ui.hasCesiumIonToken() ? TerrainSource.ION : TerrainSource.FLAT, ui.modelMaxDistanceM(),
				ui.iconMaxDistanceM(), new UiConfigDto.Conflict(conflict.warnHorizontalM(), conflict.warnVerticalM(),
						conflict.criticalHorizontalM(), conflict.criticalVerticalM(),
						conflict.loiterRadiusM()));
	}

	@Operation(summary = "Arayüz ayarları",
			description = "3D görünümün arazi kaynağı ve Cesium ion token'ı (.env: CESIUM_ION_TOKEN), İHA gösterim "
					+ "uzaklıkları ve çarpışma koruma silindirleri. Token yoksa cesiumIonToken null, terrainSource FLAT "
					+ "olur ve 3D görünüm düz araziyle açılır. Yanıt önbelleğe alınmaz.")
	@ApiResponse(responseCode = "200", description = "Arayüz ayarları",
			content = @Content(schema = @Schema(implementation = UiConfigDto.class)))
	@GetMapping("/api/ui/config")
	public ResponseEntity<UiConfigDto> config() {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(config);
	}

}
