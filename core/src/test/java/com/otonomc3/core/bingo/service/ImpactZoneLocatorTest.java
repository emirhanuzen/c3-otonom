package com.otonomc3.core.bingo.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.otonomc3.core.geofence.dto.GeoJsonPolygonDto;
import com.otonomc3.core.geofence.persistence.GeofenceEntity;
import com.otonomc3.core.geofence.persistence.GeofenceRepository;
import com.otonomc3.core.geofence.service.GeofenceKind;
import com.otonomc3.core.geofence.service.GeofenceSource;
import com.otonomc3.core.geofence.service.GeofenceValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Asks the real PostGIS database (docker compose up postgis) which zone an estimated impact point lies in. The
 * zones are made far out in the Atlantic, where no real zone is, with unique names, and deleted afterwards. A
 * square of 0.01 degrees is about 1.1 km.
 */
@SpringBootTest
class ImpactZoneLocatorTest {

	private static final Instant CREATED = Instant.parse("2026-12-01T12:00:00Z");

	@Autowired
	private ImpactZoneLocator locator;

	@Autowired
	private GeofenceRepository repository;

	private final List<Long> created = new ArrayList<>();

	@AfterEach
	void deleteZones() {
		created.forEach(repository::deleteById);
	}

	@Test
	void aPointInsideAnEffectiveZoneIsInIt() {
		String zone = save(-30.00, 10.00, true);

		assertThat(locator.zoneAt(10.005, -29.995)).hasValue(zone);
	}

	@Test
	void aPointOutsideIsInNoZone() {
		save(-31.00, 11.00, true);

		// About 1 km east of the square.
		assertThat(locator.zoneAt(11.005, -30.98)).isEmpty();
	}

	@Test
	void anInactiveZoneDoesNotCount() {
		save(-32.00, 12.00, false);

		assertThat(locator.zoneAt(12.005, -31.995)).isEmpty();
	}

	/** A square of 0.01 degrees from (west, south); its unique name. */
	private String save(double west, double south, boolean active) {
		String name = "TEST-IMPACT-" + UUID.randomUUID();
		double east = west + 0.01;
		double north = south + 0.01;
		GeofenceEntity entity = new GeofenceEntity();
		entity.setName(name);
		entity.setKind(GeofenceKind.TEMPORARY);
		entity.setSource(GeofenceSource.OPERATOR);
		entity.setArea(GeofenceValidator.toPolygon(new GeoJsonPolygonDto("Polygon", List.of(List.of(
				List.of(west, south), List.of(east, south), List.of(east, north), List.of(west, north),
				List.of(west, south))))));
		entity.setActive(active);
		entity.setCreatedAt(CREATED);
		created.add(repository.saveAndFlush(entity).getId());
		return name;
	}

}
