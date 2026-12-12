package com.otonomc3.core.geofence.mapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.otonomc3.core.geofence.dto.GeoJsonPolygonDto;
import com.otonomc3.core.geofence.dto.GeofenceFeatureDto;
import com.otonomc3.core.geofence.persistence.GeofenceEntity;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Polygon;
import org.mapstruct.Context;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

/**
 * GeofenceEntity to a GeoJSON Feature (GeofenceFeatureDto). Whether a zone is effective is the entity's
 * own rule (GeofenceEntity.isEffective), asked for the time the caller gives.
 */
@Mapper
public interface GeofenceMapper {

	/** @param at the time {@code properties.effective} is computed for */
	@Mapping(target = "type", constant = GeofenceFeatureDto.TYPE)
	@Mapping(target = "geometry", source = "area")
	@Mapping(target = "properties", source = "entity")
	GeofenceFeatureDto toFeature(GeofenceEntity entity, @Context Instant at);

	@Mapping(target = "effective", source = "entity", qualifiedByName = "effective")
	GeofenceFeatureDto.Properties toProperties(GeofenceEntity entity, @Context Instant at);

	@Named("effective")
	default boolean effective(GeofenceEntity entity, @Context Instant at) {
		return entity.isEffective(at);
	}

	/** The JTS polygon (x = longitude, y = latitude) as a GeoJSON Polygon: the shell, then the holes. */
	default GeoJsonPolygonDto toGeoJson(Polygon polygon) {
		if (polygon == null) {
			return null;
		}
		List<List<List<Double>>> rings = new ArrayList<>(1 + polygon.getNumInteriorRing());
		rings.add(positions(polygon.getExteriorRing()));
		for (int i = 0; i < polygon.getNumInteriorRing(); i++) {
			rings.add(positions(polygon.getInteriorRingN(i)));
		}
		return new GeoJsonPolygonDto(GeoJsonPolygonDto.TYPE, rings);
	}

	/** Each position as [longitude, latitude]. */
	private static List<List<Double>> positions(LineString ring) {
		List<List<Double>> positions = new ArrayList<>(ring.getNumPoints());
		for (Coordinate c : ring.getCoordinates()) {
			positions.add(List.of(c.getX(), c.getY()));
		}
		return positions;
	}

}
