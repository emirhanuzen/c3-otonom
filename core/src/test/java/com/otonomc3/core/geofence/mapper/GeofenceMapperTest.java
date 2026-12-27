package com.otonomc3.core.geofence.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.otonomc3.core.geofence.dto.GeoJsonPolygonDto;
import com.otonomc3.core.geofence.dto.GeofenceFeatureDto;
import com.otonomc3.core.geofence.persistence.GeofenceEntity;
import com.otonomc3.core.geofence.service.GeofenceKind;
import com.otonomc3.core.geofence.service.GeofenceSource;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;

/**
 * GeofenceMapper gives exactly what GeofenceFeatureDto.from and GeoJsonPolygonDto.from gave before the
 * move to MapStruct.
 */
class GeofenceMapperTest {

	private static final Instant T0 = Instant.parse("2026-11-08T12:00:00Z");
	private static final GeometryFactory WGS84 = new GeometryFactory(new PrecisionModel(), 4326);

	private final GeofenceMapper mapper = new GeofenceMapperImpl();

	@Test
	void effectiveZoneWithAHoleEqualsTheOldConversion() {
		GeofenceEntity entity = zone(withHole());
		entity.setValidFrom(T0.minusSeconds(60));

		GeofenceFeatureDto dto = mapper.toFeature(entity, T0);

		assertThat(dto).isEqualTo(legacyFrom(entity, T0));
		assertThat(dto.properties().effective()).isTrue();
		assertThat(dto.geometry().coordinates()).hasSize(2);
	}

	@Test
	void inactiveZoneEqualsTheOldConversion() {
		GeofenceEntity entity = zone(square());
		entity.setActive(false);

		GeofenceFeatureDto dto = mapper.toFeature(entity, T0);

		assertThat(dto).isEqualTo(legacyFrom(entity, T0));
		assertThat(dto.properties().effective()).isFalse();
	}

	@Test
	void zoneOutsideItsWindowAtTheGivenTimeEqualsTheOldConversion() {
		GeofenceEntity entity = zone(square());
		entity.setKind(GeofenceKind.TEMPORARY);
		entity.setValidFrom(T0.plusSeconds(3600));
		entity.setValidUntil(T0.plusSeconds(7200));

		assertThat(mapper.toFeature(entity, T0)).isEqualTo(legacyFrom(entity, T0));
		assertThat(mapper.toFeature(entity, T0).properties().effective()).isFalse();
		assertThat(mapper.toFeature(entity, T0.plusSeconds(4000))).isEqualTo(legacyFrom(entity, T0.plusSeconds(4000)));
		assertThat(mapper.toFeature(entity, T0.plusSeconds(4000)).properties().effective()).isTrue();
	}

	private static GeofenceEntity zone(Polygon area) {
		GeofenceEntity entity = new GeofenceEntity();
		entity.setId(12L);
		entity.setName("Pist yaklaşma koridoru");
		entity.setArea(area);
		entity.setActive(true);
		entity.setKind(GeofenceKind.PERMANENT);
		entity.setSource(GeofenceSource.OSM);
		entity.setExternalId("way/209197903");
		entity.setFloorM(0.0);
		entity.setCeilingM(450.0);
		entity.setCreatedAt(T0.minusSeconds(86400));
		return entity;
	}

	private static Polygon square() {
		return WGS84.createPolygon(ring(39.28, 38.60, 39.29, 38.61));
	}

	private static Polygon withHole() {
		return WGS84.createPolygon(ring(39.28, 38.60, 39.30, 38.62),
				new LinearRing[] { ring(39.285, 38.605, 39.29, 38.61) });
	}

	private static LinearRing ring(double minLon, double minLat, double maxLon, double maxLat) {
		return WGS84.createLinearRing(new Coordinate[] { new Coordinate(minLon, minLat),
				new Coordinate(maxLon, minLat), new Coordinate(maxLon, maxLat), new Coordinate(minLon, maxLat),
				new Coordinate(minLon, minLat) });
	}

	/** The body of the removed GeofenceFeatureDto.from, kept as the reference. */
	private static GeofenceFeatureDto legacyFrom(GeofenceEntity entity, Instant at) {
		return new GeofenceFeatureDto(GeofenceFeatureDto.TYPE, entity.getId(), legacyGeoJson(entity.getArea()),
				new GeofenceFeatureDto.Properties(entity.getId(), entity.getName(), entity.isActive(), entity.getKind(),
						entity.getSource(), entity.getValidFrom(), entity.getValidUntil(), entity.getFloorM(),
						entity.getCeilingM(), entity.getAltitudeRef(), entity.isEffective(at)));
	}

	/** The body of the removed GeoJsonPolygonDto.from, kept as the reference. */
	private static GeoJsonPolygonDto legacyGeoJson(Polygon polygon) {
		List<List<List<Double>>> rings = new ArrayList<>(1 + polygon.getNumInteriorRing());
		rings.add(legacyRing(polygon.getExteriorRing()));
		for (int i = 0; i < polygon.getNumInteriorRing(); i++) {
			rings.add(legacyRing(polygon.getInteriorRingN(i)));
		}
		return new GeoJsonPolygonDto(GeoJsonPolygonDto.TYPE, rings);
	}

	private static List<List<Double>> legacyRing(LineString ring) {
		List<List<Double>> positions = new ArrayList<>(ring.getNumPoints());
		for (Coordinate c : ring.getCoordinates()) {
			positions.add(List.of(c.getX(), c.getY()));
		}
		return positions;
	}

}
