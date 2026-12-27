package com.otonomc3.core.geofence.dto;

import java.time.Instant;

import com.otonomc3.core.geofence.service.AltitudeReference;
import com.otonomc3.core.geofence.service.GeofenceKind;
import com.otonomc3.core.geofence.service.GeofenceSource;
import io.swagger.v3.oas.annotations.media.Schema;

/** One no-fly zone as a GeoJSON Feature. */
@Schema(description = "Yasak bölge, GeoJSON Feature olarak")
public record GeofenceFeatureDto(
		@Schema(description = "Her zaman \"Feature\"", example = "Feature")
		String type,
		@Schema(description = "Bölgenin kimliği; properties.id ile aynı", example = "1")
		Long id,
		GeoJsonPolygonDto geometry,
		Properties properties) {

	public static final String TYPE = "Feature";

	/**
	 * @param active     switched by the operator; an inactive zone is never effective
	 * @param validFrom  null: no start time
	 * @param validUntil null: no end time
	 * @param floorM     metres above altitudeRef; null: from the ground up
	 * @param ceilingM   metres above altitudeRef; null: no ceiling
	 * @param effective  active and inside the validity window at the requested time; only effective zones raise alarms
	 */
	public record Properties(
			@Schema(example = "1") Long id,
			@Schema(example = "Pist yaklaşma koridoru") String name,
			@Schema(description = "Operatörün açıp kapattığı anahtar; pasif bölge hiçbir zaman etkin değildir",
					example = "true") boolean active,
			@Schema(description = "PERMANENT: içe aktarılmış, API'den değiştirilemez; TEMPORARY: geçici; MISSION: görev",
					example = "TEMPORARY") GeofenceKind kind,
			@Schema(description = "OSM: OpenStreetMap'ten içe aktarıldı; OPERATOR: operatör çizdi",
					example = "OPERATOR") GeofenceSource source,
			@Schema(description = "Bölgenin başladığı an; null: başlangıç yok", example = "2026-11-08T12:00:00Z")
			Instant validFrom,
			@Schema(description = "Bölgenin bittiği an; null: süresiz", example = "2026-11-08T18:00:00Z")
			Instant validUntil,
			@Schema(description = "Taban, m (altitudeRef'e göre); null: yerden başlar. Taban ve tavan yalnız 3D görünümde "
					+ "çizilir; alarm, rota ve otopilot sınırları irtifaya bakmaz", example = "0")
			Double floorM,
			@Schema(description = "Tavan, m (altitudeRef'e göre); null: tavan yok", example = "300")
			Double ceilingM,
			@Schema(description = "Tabanın ve tavanın dayanağı: AGL (yerden) ya da MSL (deniz seviyesinden)",
					example = "AGL") AltitudeReference altitudeRef,
			@Schema(description = "İstenen anda aktif ve geçerlilik aralığında; yalnızca etkin bölgeler alarm üretir",
					example = "true") boolean effective) {
	}

}
