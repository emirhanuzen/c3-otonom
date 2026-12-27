package com.otonomc3.core.operation.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.otonomc3.core.command.messaging.CommandPublisher;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.drone.service.Telemetry;
import com.otonomc3.core.mission.dto.MissionRequestDto;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.service.MissionService;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationEventDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.persistence.OperationRepository;
import com.otonomc3.core.testsupport.LoggedInUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The approval flow, the preflight checks and the scheduler against the real PostGIS database, with a clock the
 * test moves. Drones 9601.. ; every row written is deleted afterwards. The scheduler's tick is called directly.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(LoggedInUser.class)
class ScheduledOperationTest {

	private static final int DRONE = 9601;
	private static final long ALARM = 990_000_601L;

	static final class MovableClock extends Clock {

		Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

	}

	private static final MovableClock CLOCK = new MovableClock();

	@TestBean
	private Clock clock;

	static Clock clock() {
		return CLOCK;
	}

	@Autowired
	private OperationService service;

	@Autowired
	private OperationCommandService commands;

	@Autowired
	private CommandService commandService;

	@Autowired
	private OperationScheduler scheduler;

	@Autowired
	private OperationRepository repository;

	@Autowired
	private OperationEventService events;

	@Autowired
	private PreflightCheck preflight;

	@Autowired
	private MissionService missions;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private DroneLiveStateService liveStates;

	@MockitoBean
	private CommandPublisher commandPublisher;

	private final List<Long> operations = new ArrayList<>();
	private long mission;

	@BeforeEach
	void setUp() {
		CLOCK.now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		live(healthy(), LinkStatus.ONLINE);
		mission = missions.create(new MissionRequestDto("Saatli test", List.of(
				new MissionWaypointDto(10.0, 10.0, 100.0), new MissionWaypointDto(10.01, 10.01, 100.0)), false)).id();
	}

	@AfterEach
	void cleanUp() {
		operations.forEach(id -> jdbc.update("DELETE FROM operation WHERE id = ?", id));
		jdbc.update("DELETE FROM alarm WHERE id = ?", ALARM);
		jdbc.update("DELETE FROM command WHERE drone_id = ?", DRONE);
		jdbc.update("DELETE FROM drone_mission WHERE drone_id = ?", DRONE);
		missions.delete(mission);
	}

	// --- Approval ------------------------------------------------------------------------

	@Test
	void approvalIsStoredWithItsNamesAndLogged() {
		long id = create(null, false);

		service.submit(id, " Ali ");
		assertThatThrownBy(() -> service.update(id, new OperationRequestDto("Başka", null)))
				.isInstanceOf(OperationStateException.class);
		assertThatThrownBy(() -> service.addDrone(id, new OperationDroneRequestDto(DRONE + 1, null)))
				.isInstanceOf(OperationStateException.class);
		assertThatThrownBy(() -> commands.start(id)).isInstanceOf(OperationStateException.class);
		OperationDto rejected = service.reject(id, "Veli", "Görev eksik");

		assertThat(rejected.status()).isEqualTo(OperationStatus.PLANNED);
		assertThat(service.find(id).approval().rejectionReason()).isEqualTo("Görev eksik");
		assertThat(service.find(id).approval().rejectedBy()).isEqualTo("Veli");

		service.submit(id, "Ali");
		OperationDto approved = service.approve(id, "Ayşe");

		assertThat(service.find(id)).isEqualTo(approved);
		assertThat(approved.approval().submittedBy()).isEqualTo("Ali");
		assertThat(approved.approval().approvedBy()).isEqualTo("Ayşe");
		assertThat(approved.approval().rejectionReason()).isNull();
		assertThat(approved.schedule().state()).isNull();
		// Who did it is the event's actor (theEndpointsTakeTheNameFromTheLogin).
		assertThat(summaries(id)).contains("Operasyon onaya gönderildi", "Operasyon reddedildi: Görev eksik",
				"Operasyon onaylandı");
	}

	@Test
	void theEndpointsTakeTheNameFromTheLogin() throws Exception {
		long id = create(null, false);
		String url = "/api/operations/" + id;

		mvc.perform(post(url + "/approve")).andExpect(status().isConflict());
		// The "by" of an older client is ignored.
		mvc.perform(post(url + "/submit").contentType(MediaType.APPLICATION_JSON).content("{\"by\":\"Sahte\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ONAY_BEKLIYOR"))
				.andExpect(jsonPath("$.approval.submittedBy").value(LoggedInUser.NAME));
		mvc.perform(post(url + "/reject").contentType(MediaType.APPLICATION_JSON).content("{\"by\":\"Ayşe\"}"))
				.andExpect(status().isBadRequest());
		mvc.perform(post(url + "/reject").with(user("veli").roles("ONAYLAYICI")).contentType(MediaType.APPLICATION_JSON)
				.content("{\"by\":\"Sahte\",\"reason\":\"Eksik\"}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.approval.rejectedBy").value("veli"));

		assertThat(events.find(id, null)).filteredOn(event -> event.type() == OperationEventType.STATUS_CHANGED)
				.extracting(OperationEventDto::summary, OperationEventDto::actor)
				.contains(tuple("Operasyon onaya gönderildi", LoggedInUser.NAME),
						tuple("Operasyon reddedildi: Eksik", "veli"));
	}

	@Test
	void nobodyApprovesTheirOwnSubmissionNotEvenAnAdministrator() throws Exception {
		long id = create(null, false);
		String url = "/api/operations/" + id;
		mvc.perform(post(url + "/submit")).andExpect(status().isOk());

		mvc.perform(post(url + "/approve")).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value(startsWith("Kendi onaya gönderdiğiniz")));
		mvc.perform(post(url + "/approve").with(user(LoggedInUser.NAME).roles("ONAYLAYICI")))
				.andExpect(status().isForbidden());
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.ONAY_BEKLIYOR);

		mvc.perform(post(url + "/approve").with(user("ayse").roles("ONAYLAYICI"))).andExpect(status().isOk())
				.andExpect(jsonPath("$.approval.approvedBy").value("ayse"));
	}

	@Test
	void aCommandCarriesTheNameOfItsUserAndASafetyActionNone() throws Exception {
		airborne();
		mvc.perform(post("/api/drones/" + DRONE + "/commands").contentType(MediaType.APPLICATION_JSON)
				.content("{\"type\":\"RTL\"}")).andExpect(status().is2xxSuccessful());
		commandService.issue(DRONE, CommandType.LOITER, null);

		assertThat(jdbc.queryForList("SELECT issued_by FROM command WHERE drone_id = ? ORDER BY issued_at, type DESC",
				String.class, DRONE)).containsExactlyInAnyOrder(LoggedInUser.NAME, null);
	}

	@Test
	void aPlannedTimeInThePastIsNotSubmittedAndAutoStartNeedsATime() {
		long id = create(CLOCK.now.minus(Duration.ofMinutes(16)), false);

		assertThatThrownBy(() -> service.submit(id, "Ali")).isInstanceOf(OperationStartRefusedException.class);
		assertThatThrownBy(() -> service.create(new OperationRequestDto("x", null, null, true)))
				.isInstanceOf(InvalidOperationQueryException.class);
	}

	// --- Preflight -------------------------------------------------------------------------

	@Test
	void everyCheckCanFail() {
		long id = create(null, false);
		assertThat(preflight.failures(id)).isEmpty();

		live(healthy(), LinkStatus.STALE);
		assertThat(preflight.failures(id)).containsExactly("IHA-9601: çevrimdışı");

		live(drone().battery(30).gpsFix(2), LinkStatus.ONLINE);
		assertThat(preflight.failures(id)).containsExactly("IHA-9601: batarya %30 eşiğinin üstünde değil",
				"IHA-9601: GPS 3D fix yok");

		live(drone(), LinkStatus.ONLINE);
		assertThat(preflight.failures(id)).containsExactly("IHA-9601: batarya bilinmiyor", "IHA-9601: GPS 3D fix yok");

		live(healthy(), LinkStatus.ONLINE);
		alarm("GPS_SPOOFING", "WARNING");
		assertThat(preflight.failures(id)).containsExactly("IHA-9601: GPS sahteciliği alarmı var");
		alarm("COLLISION_RISK", "WARNING");
		assertThat(preflight.failures(id)).containsExactly("IHA-9601: çarpışma riski alarmı var");
		alarm("GEOFENCE_VIOLATION", "CRITICAL");
		assertThat(preflight.failures(id)).containsExactly("IHA-9601: kritik alarm var (deneme)");
		alarm("LOW_BATTERY", "WARNING");
		assertThat(preflight.failures(id)).isEmpty();

		long spareOnly = service.create(new OperationRequestDto("Yedek", null)).id();
		operations.add(spareOnly);
		service.addDrone(spareOnly, new OperationDroneRequestDto(DRONE, null));
		assertThat(preflight.failures(spareOnly)).containsExactly("Görev atanmış İHA yok");
	}

	// --- The scheduler ---------------------------------------------------------------------

	@Test
	void atItsTimeTheOperatorIsAskedAndNothingStartsByItself() {
		Instant planned = CLOCK.now.plus(Duration.ofHours(1));
		long id = approved(planned, false);

		scheduler.tick();
		assertThat(state(id)).isEqualTo(ScheduleState.WAITING);
		assertThat(service.find(id).schedule().startDeadlineAt()).isEqualTo(planned.plus(Duration.ofMinutes(15)));

		CLOCK.now = planned;
		scheduler.tick();
		scheduler.tick();

		assertThat(state(id)).isEqualTo(ScheduleState.READY);
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.ONAYLANDI);
		assertThat(summaries(id)).filteredOn(OperationScheduler.READY::equals).hasSize(1);

		assertThat(commands.start(id).operation().status()).isEqualTo(OperationStatus.ACTIVE);
		assertThat(service.find(id).schedule().state()).isNull();
	}

	@Test
	void aFailedCheckBlocksUntilItPasses() {
		Instant planned = CLOCK.now.plus(Duration.ofHours(1));
		long id = approved(planned, true);
		live(drone().battery(20).gpsFix(3), LinkStatus.ONLINE);
		CLOCK.now = planned.plusSeconds(1);

		scheduler.tick();
		scheduler.tick();

		assertThat(state(id)).isEqualTo(ScheduleState.BLOCKED);
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.ONAYLANDI);
		assertThat(service.find(id).schedule().preflightFailures())
				.containsExactly("IHA-9601: batarya %30 eşiğinin üstünde değil");
		assertThat(events.find(id, null)).filteredOn(e -> e.summary().startsWith(OperationScheduler.BLOCKED))
				.singleElement().extracting(OperationEventDto::severity).isEqualTo(OperationEventSeverity.WARN);
		assertThatThrownBy(() -> commands.start(id)).isInstanceOf(OperationStartRefusedException.class);

		live(healthy(), LinkStatus.ONLINE);
		scheduler.tick();

		// auto start: the checks pass, so it starts and its drone is commanded
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.ACTIVE);
		assertThat(summaries(id)).contains(OperationScheduler.AUTO_STARTING, "Operasyon başlatıldı");
	}

	@Test
	void aMissedWindowIsNeverStarted() {
		Instant planned = CLOCK.now.plus(Duration.ofHours(1));
		long id = approved(planned, true);
		// The core was down over the whole window: a new scheduler finds the operation in the database.
		CLOCK.now = planned.plus(Duration.ofMinutes(15)).plusSeconds(1);

		new OperationScheduler(repository, service, commands, preflight, CLOCK).tick();
		scheduler.tick();

		assertThat(state(id)).isEqualTo(ScheduleState.MISSED);
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.ONAYLANDI);
		assertThat(summaries(id)).filteredOn(OperationScheduler.MISSED::equals).hasSize(1);
		assertThatThrownBy(() -> commands.start(id)).isInstanceOf(OperationStartRefusedException.class)
				.hasMessageContaining("zamanı geçti");

		service.reject(id, "Ayşe", "Zaman geçti");
		assertThat(service.find(id).schedule().state()).isNull();
		assertThat(service.find(id).schedule().startDeadlineAt()).isNull();
	}

	// --- A changed mission drops the approval ----------------------------------------------

	@Test
	void editingAMissionDropsTheApprovalOfTheOperationsThatFlyIt() {
		Instant planned = CLOCK.now.plus(Duration.ofHours(1));
		long approved = approved(planned, true);
		long waiting = create(null, false);
		service.submit(waiting, "Ali");

		missions.update(mission, route("Saatli test", 120.0));

		for (long id : List.of(approved, waiting)) {
			OperationDto operation = service.find(id);
			assertThat(operation.status()).isEqualTo(OperationStatus.PLANNED);
			assertThat(operation.approval().approvedBy()).isNull();
			assertThat(operation.approval().rejectedBy()).isNull();
			assertThat(operation.approval().rejectionReason()).isEqualTo(OperationService.APPROVAL_DROPPED);
			assertThat(operation.schedule().state()).isNull();
			assertThat(operation.schedule().startDeadlineAt()).isNull();
			assertThat(events.find(id, null))
					.filteredOn(event -> event.summary().equals("Görev değişti, onay düştü"))
					.singleElement()
					.satisfies(event -> assertThat(event.severity()).isEqualTo(OperationEventSeverity.WARN));
		}
		// Its time comes: nothing is started by itself or by hand.
		CLOCK.now = planned.plusSeconds(1);
		scheduler.tick();
		assertThat(service.find(approved).status()).isEqualTo(OperationStatus.PLANNED);
		assertThatThrownBy(() -> commands.start(approved)).isInstanceOf(OperationStateException.class);
	}

	@Test
	void savingAMissionUnchangedKeepsTheApprovalAndDeletingItDropsIt() {
		long other = missions.create(route("Silinecek", 100.0)).id();
		long id = create(null, false);
		service.removeDrone(id, DRONE);
		service.addDrone(id, new OperationDroneRequestDto(DRONE, other));
		service.submit(id, "Ali");
		service.approve(id, "Ayşe");

		missions.update(other, route("Silinecek", 100.0));
		missions.update(mission, route("Başka görev", 100.0));
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.ONAYLANDI);

		missions.delete(other);
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.PLANNED);
		assertThat(summaries(id)).contains(OperationService.APPROVAL_DROPPED);
	}

	@Test
	void uploadingAnotherMissionToItsDroneDropsTheApproval() {
		long other = missions.create(route("Elle yüklenen", 100.0)).id();
		long id = approved(null, false);
		airborne();

		missions.assign(mission, DRONE);
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.ONAYLANDI);

		missions.assign(other, DRONE);
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.PLANNED);
		missions.delete(other);
	}

	@Test
	void aRunningOperationStaysAsItIs() {
		long other = missions.create(route("Elle yüklenen", 100.0)).id();
		long id = approved(null, false);
		airborne();
		commands.start(id);

		missions.update(mission, route("Saatli test", 120.0));
		missions.assign(other, DRONE);
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.ACTIVE);

		commands.pause(id);
		missions.update(mission, route("Saatli test", 130.0));
		assertThat(service.find(id).status()).isEqualTo(OperationStatus.PAUSED);
		assertThat(service.find(id).approval().approvedBy()).isEqualTo("Ayşe");
		assertThat(summaries(id)).doesNotContain(OperationService.APPROVAL_DROPPED);
		missions.delete(other);
	}

	// --- Helpers ---------------------------------------------------------------------------

	private static MissionRequestDto route(String name, double alt) {
		return new MissionRequestDto(name, List.of(new MissionWaypointDto(10.0, 10.0, alt),
				new MissionWaypointDto(10.01, 10.01, alt)), false);
	}

	private static Telemetry healthy() {
		return drone().at(10.0, 10.0).armed(false).altRel(0.0).battery(90).gpsFix(3);
	}

	/** A mission is only uploaded by hand to a drone in the air. */
	private void airborne() {
		live(healthy().armed(true).altRel(100.0), LinkStatus.ONLINE);
	}

	private void live(Telemetry telemetry, LinkStatus link) {
		when(liveStates.find(anyInt())).thenAnswer(call -> Optional.of(telemetry.id(call.getArgument(0)).state(link)));
	}

	private long create(Instant planned, boolean autoStart) {
		long id = service.create(new OperationRequestDto("Saatli", null, planned, autoStart)).id();
		operations.add(id);
		service.addDrone(id, new OperationDroneRequestDto(DRONE, mission));
		return id;
	}

	private long approved(Instant planned, boolean autoStart) {
		long id = create(planned, autoStart);
		service.submit(id, "Ali");
		service.approve(id, "Ayşe");
		return id;
	}

	private ScheduleState state(long id) {
		return service.find(id).schedule().state();
	}

	private List<String> summaries(long id) {
		return events.find(id, null).stream().map(OperationEventDto::summary).toList();
	}

	/** One active alarm of the drone, replacing the one before. */
	private void alarm(String type, String severity) {
		jdbc.update("DELETE FROM alarm WHERE id = ?", ALARM);
		jdbc.update("INSERT INTO alarm (id, drone_id, type, severity, message, raised_at, updated_at) "
				+ "VALUES (?, ?, ?, ?, 'deneme', now(), now())", ALARM, DRONE, type, severity);
	}

}
