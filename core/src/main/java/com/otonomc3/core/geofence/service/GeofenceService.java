package com.otonomc3.core.geofence.service;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.otonomc3.core.config.WebSocketConfig;
import com.otonomc3.core.geofence.dto.GeofenceCreateRequestDto;
import com.otonomc3.core.geofence.dto.GeofenceFeatureCollectionDto;
import com.otonomc3.core.geofence.dto.GeofenceFeatureDto;
import com.otonomc3.core.geofence.mapper.GeofenceMapper;
import com.otonomc3.core.geofence.persistence.GeofenceEntity;
import com.otonomc3.core.geofence.persistence.GeofenceRepository;
import org.locationtech.jts.geom.Polygon;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Stores the operators' no-fly zones and sends the full, current FeatureCollection
 * to /topic/geofences after every change, and also when a zone becomes effective or
 * stops being effective because of its validFrom/validUntil (checked every
 * otonom.geofence.effectiveness-check-interval).
 *
 * <p>PERMANENT zones are only changed by {@link GeofenceImporter}; changing or
 * deleting one here throws {@link PermanentGeofenceException}.
 *
 * <p>Every repository call runs in its own transaction, so the collection is only
 * sent after the change is committed. Every send is also published as a
 * {@link GeofencesChangedEvent}, so the onboard fences (FenceSyncService) follow.
 */
@Service
public class GeofenceService {

	public static final String TOPIC = WebSocketConfig.TOPIC_PREFIX + "/geofences";

	private static final Set<String> UPDATABLE_FIELDS = Set.of("active", "validFrom", "validUntil",
			"floorM", "ceilingM", "altitudeRef");
	/** Above any ceiling an operator could mean, and any aircraft of the fleet (m). */
	private static final double MAX_ALTITUDE_M = 20_000;
	/** Below the lowest land on Earth, for a floor above mean sea level (m). */
	private static final double MIN_MSL_M = -500;

	private final GeofenceRepository repository;
	private final SimpMessageSendingOperations messagingTemplate;
	private final ApplicationEventPublisher eventPublisher;
	private final Clock clock;
	private final GeofenceMapper mapper;

	/** Ids of the effective zones as last sent; null before the first check. Guarded by this. */
	private List<Long> lastEffectiveIds;

	public GeofenceService(GeofenceRepository repository, SimpMessageSendingOperations messagingTemplate,
			ApplicationEventPublisher eventPublisher, Clock clock, GeofenceMapper mapper) {
		this.repository = repository;
		this.messagingTemplate = messagingTemplate;
		this.eventPublisher = eventPublisher;
		this.clock = clock;
		this.mapper = mapper;
	}

	/**
	 * All zones that are not deleted, effective or not, ordered by id.
	 *
	 * @param at the time properties.effective is computed for
	 */
	public GeofenceFeatureCollectionDto findAll(Instant at) {
		return GeofenceFeatureCollectionDto.of(repository.findAllByDeletedAtIsNullOrderByIdAsc().stream()
				.map(entity -> mapper.toFeature(entity, at))
				.toList());
	}

	/**
	 * Creates an active operator zone.
	 *
	 * @throws InvalidGeofenceException when the kind is PERMANENT, validUntil is not after validFrom,
	 *                                  the ceiling is not above the floor, or the polygon is malformed, not valid (ST_IsValid) or larger than 50 km²
	 */
	public GeofenceFeatureDto create(GeofenceCreateRequestDto request) {
		GeofenceKind kind = request.kind();
		if (kind == GeofenceKind.PERMANENT) {
			throw new InvalidGeofenceException("kind must be TEMPORARY or MISSION; PERMANENT zones are only imported");
		}
		checkValidity(request.validFrom(), request.validUntil());
		AltitudeReference altitudeRef = request.altitudeRef() == null ? AltitudeReference.AGL : request.altitudeRef();
		checkAltitude(request.floorM(), request.ceilingM(), altitudeRef);
		Polygon polygon = GeofenceValidator.toPolygon(request.polygon());
		checkInDatabase(polygon);

		GeofenceEntity entity = new GeofenceEntity();
		entity.setName(request.name().trim());
		entity.setArea(polygon);
		entity.setActive(true);
		entity.setKind(kind == null ? GeofenceKind.TEMPORARY : kind);
		entity.setSource(GeofenceSource.OPERATOR);
		entity.setValidFrom(request.validFrom());
		entity.setValidUntil(request.validUntil());
		entity.setFloorM(request.floorM());
		entity.setCeilingM(request.ceilingM());
		entity.setAltitudeRef(altitudeRef);
		Instant now = clock.instant();
		entity.setCreatedAt(now);
		GeofenceFeatureDto created = mapper.toFeature(repository.save(entity), now);
		publish();
		return created;
	}

	/**
	 * Changes the given fields: active (true/false), validFrom and validUntil (an
	 * ISO 8601 time, or null to remove the bound), floorM and ceilingM (metres, or
	 * null to remove the bound) and altitudeRef. Fields left out stay as they are.
	 *
	 * @throws GeofenceNotFoundException  when the zone does not exist
	 * @throws PermanentGeofenceException when the zone is PERMANENT
	 * @throws InvalidGeofenceException   when a field is unknown or has a wrong value, no field is
	 *                                    given, validUntil would not be after validFrom, or the ceiling
	 *                                    would not be above the floor
	 */
	public GeofenceFeatureDto update(long id, Map<String, Object> changes) {
		GeofenceEntity entity = loadChangeable(id);
		if (changes == null || changes.isEmpty()) {
			throw new InvalidGeofenceException("En az bir alan verilmeli: active, validFrom, validUntil, floorM, "
					+ "ceilingM, altitudeRef");
		}
		for (String field : changes.keySet()) {
			if (!UPDATABLE_FIELDS.contains(field)) {
				throw new InvalidGeofenceException("Bilinmeyen alan: " + field + "; yalnız active, validFrom, validUntil, "
						+ "floorM, ceilingM ve altitudeRef değiştirilebilir");
			}
		}
		if (changes.containsKey("active")) {
			if (!(changes.get("active") instanceof Boolean active)) {
				throw new InvalidGeofenceException("active must be true or false");
			}
			entity.setActive(active);
		}
		if (changes.containsKey("validFrom")) {
			entity.setValidFrom(instant(changes.get("validFrom"), "validFrom"));
		}
		if (changes.containsKey("validUntil")) {
			entity.setValidUntil(instant(changes.get("validUntil"), "validUntil"));
		}
		checkValidity(entity.getValidFrom(), entity.getValidUntil());
		if (changes.containsKey("floorM")) {
			entity.setFloorM(metres(changes.get("floorM"), "floorM"));
		}
		if (changes.containsKey("ceilingM")) {
			entity.setCeilingM(metres(changes.get("ceilingM"), "ceilingM"));
		}
		if (changes.containsKey("altitudeRef")) {
			entity.setAltitudeRef(altitudeRef(changes.get("altitudeRef")));
		}
		checkAltitude(entity.getFloorM(), entity.getCeilingM(), entity.getAltitudeRef());
		GeofenceFeatureDto updated = mapper.toFeature(repository.save(entity), clock.instant());
		publish();
		return updated;
	}

	/**
	 * Takes the zone out of force for good. Its row stays, marked with the time, so that the replay of an earlier
	 * flight still shows it (docs/design/3d-gorunum.md, K2).
	 *
	 * @throws GeofenceNotFoundException  when the zone does not exist
	 * @throws PermanentGeofenceException when the zone is PERMANENT
	 */
	public void delete(long id) {
		loadChangeable(id);
		if (repository.softDelete(id, clock.instant()) == 0) {
			throw new GeofenceNotFoundException(id);
		}
		publish();
	}

	/** Sends the current collection to /topic/geofences. */
	public synchronized void publish() {
		GeofenceFeatureCollectionDto collection = findAll(clock.instant());
		lastEffectiveIds = collection.features().stream()
				.filter(feature -> feature.properties().effective())
				.map(GeofenceFeatureDto::id)
				.toList();
		messagingTemplate.convertAndSend(TOPIC, collection);
		eventPublisher.publishEvent(new GeofencesChangedEvent());
	}

	/** Sends the collection when the set of effective zones changed since it was last sent. */
	@Scheduled(fixedRateString = "${otonom.geofence.effectiveness-check-interval:10s}")
	public synchronized void publishIfEffectivenessChanged() {
		List<Long> effective = repository.findEffectiveIds(clock.instant());
		if (lastEffectiveIds == null) {
			// Clients load the list themselves when they connect; nothing changed for them yet.
			lastEffectiveIds = effective;
		} else if (!effective.equals(lastEffectiveIds)) {
			publish();
		}
	}

	private GeofenceEntity loadChangeable(long id) {
		GeofenceEntity entity = repository.findById(id)
				.filter(found -> found.getDeletedAt() == null)
				.orElseThrow(() -> new GeofenceNotFoundException(id));
		if (entity.getKind() == GeofenceKind.PERMANENT) {
			throw new PermanentGeofenceException(id);
		}
		return entity;
	}

	private static void checkValidity(Instant validFrom, Instant validUntil) {
		if (validFrom != null && validUntil != null && !validUntil.isAfter(validFrom)) {
			throw new InvalidGeofenceException("validUntil (" + validUntil + ") must be after validFrom (" + validFrom + ")");
		}
	}

	/** The ceiling has to be above the floor, or above the ground when there is no floor (AGL). */
	private static void checkAltitude(Double floorM, Double ceilingM, AltitudeReference ref) {
		double lowest = ref == AltitudeReference.AGL ? 0 : MIN_MSL_M;
		checkAltitudeRange(floorM, "Taban", lowest);
		checkAltitudeRange(ceilingM, "Tavan", lowest);
		if (ceilingM != null && ceilingM <= (floorM == null ? lowest : floorM)) {
			throw new InvalidGeofenceException(floorM == null ? "Tavan yerden yüksek olmalı"
					: "Tavan tabandan yüksek olmalı");
		}
	}

	private static void checkAltitudeRange(Double value, String name, double lowest) {
		if (value != null && !(value >= lowest && value <= MAX_ALTITUDE_M)) {
			throw new InvalidGeofenceException(String.format(Locale.ROOT, "%s %.0f ile %.0f m arasında olmalı", name,
					lowest, MAX_ALTITUDE_M));
		}
	}

	private static Double metres(Object value, String field) {
		if (value == null) {
			return null;
		}
		if (value instanceof Number number) {
			return number.doubleValue();
		}
		throw new InvalidGeofenceException(field + " null ya da metre cinsinden bir sayı olmalı");
	}

	private static AltitudeReference altitudeRef(Object value) {
		for (AltitudeReference ref : AltitudeReference.values()) {
			if (ref.name().equals(value)) {
				return ref;
			}
		}
		throw new InvalidGeofenceException("altitudeRef AGL ya da MSL olmalı");
	}

	/** null, or an ISO 8601 time with a zone or offset, e.g. 2026-11-08T12:00:00Z or 2026-11-08T15:00:00+03:00. */
	private static Instant instant(Object value, String field) {
		if (value == null) {
			return null;
		}
		if (value instanceof String text) {
			try {
				return OffsetDateTime.parse(text).toInstant();
			} catch (DateTimeParseException e) {
				// Reported below.
			}
		}
		throw new InvalidGeofenceException(field + " must be null or an ISO 8601 time with an offset, "
				+ "e.g. 2026-11-08T12:00:00Z, was " + value);
	}

	private void checkInDatabase(Polygon polygon) {
		List<Object[]> rows = repository.checkPolygon(polygon.toText());
		Object[] row = rows.get(0);
		if (!Boolean.TRUE.equals(row[0])) {
			throw new InvalidGeofenceException("polygon is not valid: " + row[1]);
		}
		double area = ((Number) row[2]).doubleValue();
		if (area > GeofenceValidator.MAX_AREA_M2) {
			throw new InvalidGeofenceException(String.format(Locale.ROOT,
					"polygon covers %.2f km², at most %.0f km² is allowed",
					area / 1_000_000, GeofenceValidator.MAX_AREA_M2 / 1_000_000));
		}
	}

}
