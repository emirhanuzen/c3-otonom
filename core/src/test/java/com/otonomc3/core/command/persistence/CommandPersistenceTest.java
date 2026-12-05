package com.otonomc3.core.command.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * The command table in the real PostGIS database (docker compose up postgis): the note column of
 * V7__command_note.sql. The test's commands use drone id 9101 and are deleted afterwards.
 */
@SpringBootTest
class CommandPersistenceTest {

	private static final int DRONE = 9101;
	private static final Instant ISSUED = Instant.parse("2026-12-05T12:00:00Z");

	@Autowired
	private CommandRepository repository;

	private final List<UUID> created = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		repository.deleteAllById(created);
	}

	@Test
	void theNoteIsStoredAndSurvivesTheResult() {
		UUID id = save(CommandService.TERRAIN_FALLBACK_NOTE);

		int changed = repository.complete(id, CommandStatus.ACCEPTED, "repositioning", ISSUED.plusSeconds(1),
				EnumSet.of(CommandStatus.PENDING));

		assertThat(changed).isEqualTo(1);
		CommandEntity loaded = repository.findById(id).orElseThrow();
		assertThat(loaded.getStatus()).isEqualTo(CommandStatus.ACCEPTED);
		assertThat(loaded.getNote()).isEqualTo("Arazi verisi yok, kalkışa göre irtifa kullanıldı");
	}

	@Test
	void aCommandWithoutANoteHasNull() {
		UUID id = save(null);

		assertThat(repository.findById(id).orElseThrow().getNote()).isNull();
	}

	@Test
	void aRecentRtlOrLandIsFoundForTheAutomaticRtl() {
		save(null, CommandType.RTL);
		EnumSet<CommandType> returns = EnumSet.of(CommandType.RTL, CommandType.LAND);

		assertThat(repository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(DRONE, returns, ISSUED)).isTrue();
		assertThat(repository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(DRONE, returns,
				ISSUED.plusSeconds(1))).isFalse();
		assertThat(repository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(DRONE + 1, returns,
				ISSUED.minusSeconds(30))).isFalse();
		assertThat(repository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(DRONE, EnumSet.of(CommandType.LAND),
				ISSUED.minusSeconds(30))).isFalse();
	}

	private UUID save(String note) {
		return save(note, CommandType.GOTO);
	}

	private UUID save(String note, CommandType type) {
		CommandEntity entity = new CommandEntity();
		entity.setId(UUID.randomUUID());
		entity.setDroneId(DRONE);
		entity.setType(type);
		entity.setParams("{\"lat\":25.0,\"lon\":25.0,\"alt\":100.0,\"altFrame\":\"RELATIVE\"}");
		entity.setStatus(CommandStatus.PENDING);
		entity.setIssuedAt(ISSUED.truncatedTo(ChronoUnit.MICROS));
		entity.setNote(note);
		repository.save(entity);
		created.add(entity.getId());
		return entity.getId();
	}

}
