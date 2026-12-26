package com.otonomc3.core.bingo.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.geofence.persistence.GeofenceRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Which effective no-fly zone an estimated impact point (ImpactPoint) lies in, asked of PostGIS
 * (GeofenceRepository#findEffectiveNamesAt). The estimate is worked out on every live broadcast and alarm
 * evaluation of a drone that cannot make it home, so the answers are kept for {@link #CACHE_FOR} per point rounded
 * to about 10 m; a failed query is logged and answers "no zone" (the point is still shown).
 */
@Slf4j
@Component
public class ImpactZoneLocator {

	static final Duration CACHE_FOR = Duration.ofSeconds(5);
	/** 1e-4 degree: about 11 m of latitude. */
	private static final double GRID = 1e4;
	private static final int MAX_ENTRIES = 512;

	private final GeofenceRepository repository;
	private final Clock clock;
	private final Map<Key, Answer> cache = new ConcurrentHashMap<>();

	public ImpactZoneLocator(GeofenceRepository repository, Clock clock) {
		this.repository = repository;
		this.clock = clock;
	}

	/** The first (lowest id) effective zone containing the point; empty when none or when the query failed. */
	public Optional<String> zoneAt(double lat, double lon) {
		Instant now = clock.instant();
		Key key = new Key(Math.round(lat * GRID), Math.round(lon * GRID));
		Answer cached = cache.get(key);
		if (cached != null && Duration.between(cached.at(), now).compareTo(CACHE_FOR) < 0) {
			return Optional.ofNullable(cached.zone());
		}
		String zone;
		try {
			List<String> names = repository.findEffectiveNamesAt(lat, lon, now);
			zone = names.isEmpty() ? null : names.getFirst();
		} catch (RuntimeException e) {
			log.warn("Could not check the estimated impact point {}, {} against the no-fly zones: {}", lat, lon,
					e.toString());
			return Optional.empty();
		}
		if (cache.size() >= MAX_ENTRIES) {
			cache.clear();
		}
		cache.put(key, new Answer(zone, now));
		return Optional.ofNullable(zone);
	}

	private record Key(long lat, long lon) {
	}

	private record Answer(String zone, Instant at) {
	}

}
