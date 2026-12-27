package com.otonomc3.core.geofence.persistence;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface GeofenceRepository extends JpaRepository<GeofenceEntity, Long> {

	/**
	 * The condition of an effective zone in SQL, for the alias {@code g} and a
	 * timestamptz parameter {@code :at}. GeofenceEntity.isEffective is the same rule in Java.
	 */
	String EFFECTIVE = "g.active AND g.deleted_at IS NULL AND (g.valid_from IS NULL OR g.valid_from <= :at)"
			+ " AND (g.valid_until IS NULL OR g.valid_until > :at)";

	/** Every zone that is not deleted. */
	List<GeofenceEntity> findAllByDeletedAtIsNullOrderByIdAsc();

	/** Ids of the zones effective at {@code at}, ordered. */
	@Query(value = "SELECT g.id FROM geofence g WHERE " + EFFECTIVE + " ORDER BY g.id", nativeQuery = true)
	List<Long> findEffectiveIds(@Param("at") Instant at);

	/**
	 * The zones effective at {@code at} within {@code corridorM} metres (geography, on the spheroid)
	 * of the geodesic segment from (startLat, startLon) to (targetLat, targetLon), ordered by id.
	 */
	@Query(value = "SELECT g.* FROM geofence g WHERE " + EFFECTIVE
			+ " AND ST_DWithin(g.area, CAST(ST_MakeLine(ST_SetSRID(ST_MakePoint(:startLon, :startLat), 4326),"
			+ " ST_SetSRID(ST_MakePoint(:targetLon, :targetLat), 4326)) AS geography), :corridor)"
			+ " ORDER BY g.id", nativeQuery = true)
	List<GeofenceEntity> findEffectiveAlong(@Param("startLat") double startLat, @Param("startLon") double startLon,
			@Param("targetLat") double targetLat, @Param("targetLon") double targetLon,
			@Param("corridor") double corridorM, @Param("at") Instant at);

	/** Names of the zones effective at {@code at} that contain the point (geography, on the spheroid), ordered by id. */
	@Query(value = "SELECT g.name FROM geofence g WHERE " + EFFECTIVE
			+ " AND ST_Intersects(g.area, CAST(ST_SetSRID(ST_MakePoint(:lon, :lat), 4326) AS geography))"
			+ " ORDER BY g.id", nativeQuery = true)
	List<String> findEffectiveNamesAt(@Param("lat") double lat, @Param("lon") double lon, @Param("at") Instant at);

	/**
	 * The zones the flight replay needs, deleted ones included: those that existed and whose validity window was
	 * open at some moment of [from, to], ordered by id.
	 */
	@Query(value = "SELECT g.* FROM geofence g WHERE g.created_at <= :to"
			+ " AND (g.deleted_at IS NULL OR g.deleted_at > :from)"
			+ " AND (g.valid_from IS NULL OR g.valid_from <= :to)"
			+ " AND (g.valid_until IS NULL OR g.valid_until > :from) ORDER BY g.id", nativeQuery = true)
	List<GeofenceEntity> findWithin(@Param("from") Instant from, @Param("to") Instant to);

	/**
	 * Marks the zone deleted; its row stays for the flight replay.
	 *
	 * @return 0 when the geofence does not exist or is already deleted
	 */
	@Transactional
	@Modifying
	@Query(value = "UPDATE geofence SET deleted_at = :at WHERE id = :id AND deleted_at IS NULL", nativeQuery = true)
	int softDelete(@Param("id") long id, @Param("at") Instant at);

	/**
	 * Lets PostGIS judge a polygon before it is stored.
	 *
	 * @param wkt the polygon as WKT, x = longitude, y = latitude
	 * @return one row: valid (boolean), reason (text, "Valid Geometry" when valid)
	 *         and area in m² on the WGS84 spheroid (null when the polygon is not valid)
	 */
	@Query(value = """
			SELECT ST_IsValid(g) AS valid,
			       ST_IsValidReason(g) AS reason,
			       CASE WHEN ST_IsValid(g) THEN ST_Area(CAST(g AS geography)) END AS area
			FROM (SELECT ST_GeomFromText(:wkt, 4326) AS g) AS s
			""", nativeQuery = true)
	List<Object[]> checkPolygon(@Param("wkt") String wkt);

}
