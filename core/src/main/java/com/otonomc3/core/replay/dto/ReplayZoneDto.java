package com.otonomc3.core.replay.dto;

import java.time.Instant;

import com.otonomc3.core.geofence.dto.GeoJsonPolygonDto;
import com.otonomc3.core.geofence.service.AltitudeReference;
import com.otonomc3.core.geofence.service.GeofenceKind;
import com.otonomc3.core.geofence.service.GeofenceSource;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A no-fly zone that existed at some moment of the replay, deleted since or not. It is shown at t when
 * createdAt <= t < deletedAt and t is inside its validity window. Only the times are recorded: active is the switch
 * as it is now (or was when the zone was deleted).
 */
public record ReplayZoneDto(
		@Schema(description = "Bölgenin kimliği", example = "1") long id,
		@Schema(example = "Pist yaklaşma koridoru") String name,
		GeofenceKind kind,
		GeofenceSource source,
		GeoJsonPolygonDto geometry,
		@Schema(description = "Operatörün açıp kapattığı anahtarın bugünkü (silinmişse silindiği andaki) değeri; "
				+ "geçmişi kaydedilmez") boolean active,
		@Schema(description = "Bölgenin eklendiği an") Instant createdAt,
		@Schema(description = "Bölgenin silindiği an; null: silinmedi") Instant deletedAt,
		@Schema(description = "Geçerliliğin başlangıcı; null: başlangıç yok") Instant validFrom,
		@Schema(description = "Geçerliliğin sonu; null: süresiz") Instant validUntil,
		@Schema(description = "Taban, m (altitudeRef'e göre); null: yerden") Double floorM,
		@Schema(description = "Tavan, m (altitudeRef'e göre); null: tavan yok") Double ceilingM,
		AltitudeReference altitudeRef) {
}
