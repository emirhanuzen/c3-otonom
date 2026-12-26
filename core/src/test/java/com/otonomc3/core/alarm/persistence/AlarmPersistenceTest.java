package com.otonomc3.core.alarm.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmCondition;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.alarm.service.AlarmQuery;
import com.otonomc3.core.alarm.service.AlarmService;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Alarms about a pair of drones in the real PostGIS database (V13__alarm_peer_drone.sql). The live state is a
 * mock without drones, so the scheduled alarm evaluation raises nothing. Drone ids 9301.. are used; their rows
 * are deleted afterwards.
 */
@SpringBootTest
class AlarmPersistenceTest {

	private static final int LOW = 9301;
	private static final int HIGH = 9302;
	private static final int OTHER = 9303;

	@Autowired
	private AlarmService alarms;

	@Autowired
	private AlarmRepository repository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private DroneLiveStateService liveStates;

	@AfterEach
	void cleanUp() {
		jdbcTemplate.update("DELETE FROM alarm WHERE drone_id IN (?, ?, ?)", LOW, HIGH, OTHER);
	}

	@Test
	void thePeerIsStoredAndReadBack() {
		AlarmDto alarm = alarms.raise(LOW, HIGH, collision(), Instant.now());

		assertThat(alarm.peerDroneId()).isEqualTo(HIGH);
		assertThat(repository.findById(alarm.id()).orElseThrow().getPeerDroneId()).isEqualTo(HIGH);
		assertThat(jdbcTemplate.queryForObject("SELECT peer_drone_id FROM alarm WHERE id = ?", Integer.class,
				alarm.id())).isEqualTo(HIGH);
	}

	@Test
	void anAlarmAboutOneDroneHasNoPeer() {
		AlarmDto alarm = alarms.raise(OTHER, new AlarmCondition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING, "Batarya"),
				Instant.now());

		assertThat(alarm.peerDroneId()).isNull();
	}

	@Test
	void eitherDroneOfThePairFindsItsAlarmActiveAndCleared() {
		Instant now = Instant.now();
		AlarmDto pair = alarms.raise(LOW, HIGH, collision(), now);
		AlarmDto own = alarms.raise(HIGH, new AlarmCondition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING, "Batarya"),
				now.plusSeconds(1));
		alarms.raise(OTHER, new AlarmCondition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING, "Batarya"), now);

		assertThat(alarms.find(new AlarmQuery(true, HIGH, 10))).extracting(AlarmDto::id)
				.containsExactly(own.id(), pair.id());
		assertThat(alarms.find(new AlarmQuery(true, LOW, 10))).extracting(AlarmDto::id).containsExactly(pair.id());

		alarms.clear(pair.id(), now.plusSeconds(5));
		assertThat(alarms.find(new AlarmQuery(true, HIGH, 10))).extracting(AlarmDto::id).containsExactly(own.id());
		assertThat(alarms.find(new AlarmQuery(false, HIGH, 10))).extracting(AlarmDto::id).containsExactly(pair.id());
		assertThat(alarms.find(new AlarmQuery(false, LOW, 10))).extracting(AlarmDto::id).containsExactly(pair.id());
	}

	private static AlarmCondition collision() {
		return new AlarmCondition(AlarmType.COLLISION_RISK, AlarmSeverity.WARNING,
				"18 sn içinde 35 m yatay, 5 m dikey yaklaşacak (şu an 790 m / 6 m)");
	}

}
