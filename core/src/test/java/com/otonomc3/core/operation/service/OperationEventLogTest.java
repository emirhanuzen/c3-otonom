package com.otonomc3.core.operation.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmCondition;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.alarm.service.AlarmQuery;
import com.otonomc3.core.alarm.service.AlarmService;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.dto.CommandMessageDto;
import com.otonomc3.core.command.dto.CommandResultMessageDto;
import com.otonomc3.core.command.messaging.CommandPublishException;
import com.otonomc3.core.command.messaging.CommandPublisher;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.operation.dto.OperationDeletedMessageDto;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationDroneResultDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationEventDto;
import com.otonomc3.core.operation.dto.OperationEventMessageDto;
import com.otonomc3.core.operation.dto.OperationMessageDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The operation log end to end in the real PostGIS database: the real command, alarm and operation
 * services publish, the recorder writes. The publisher and the live state are mocks; like every test,
 * this one runs without RabbitMQ listeners and without scheduled jobs (src/test/resources/config/
 * application.properties), so nothing calls the mocks from another thread while they are stubbed. Drone ids 9201.. are used; their rows are deleted afterwards.
 */
@SpringBootTest
class OperationEventLogTest {

	private static final int MEMBER = 9201;
	private static final int OUTSIDER = 9202;

	@Autowired
	private OperationService operations;

	@Autowired
	private OperationCommandService operationCommands;

	@MockitoSpyBean
	private OperationEventService events;

	@Autowired
	private OperationEventRecorder recorder;

	@Autowired
	private CommandService commands;

	@Autowired
	private AlarmService alarms;

	@Autowired
	private ApplicationEventPublisher eventPublisher;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private CommandPublisher commandPublisher;

	@MockitoBean
	private DroneLiveStateService liveStates;

	@MockitoSpyBean
	private SimpMessagingTemplate messagingTemplate;

	private final List<Long> created = new ArrayList<>();

	@BeforeEach
	void setUp() {
		when(liveStates.find(anyInt())).thenAnswer(call -> Optional.of(drone().id(call.getArgument(0)).mode("AUTO")
				.armed(true).altRel(100.0).state()));
	}

	@AfterEach
	void cleanUp() {
		created.forEach(id -> jdbcTemplate.update("DELETE FROM operation WHERE id = ?", id));
		jdbcTemplate.update("DELETE FROM command WHERE drone_id IN (?, ?)", MEMBER, OUTSIDER);
		jdbcTemplate.update("DELETE FROM alarm WHERE drone_id IN (?, ?)", MEMBER, OUTSIDER);
	}

	// --- The operation -----------------------------------------------------------------

	@Test
	void statusChangesAndDronesAreLogged() {
		long id = create();
		operations.addDrone(id, new OperationDroneRequestDto(MEMBER, null));
		operations.transition(approved(id), OperationAction.START);
		operations.transition(id, OperationAction.PAUSE);
		operations.transition(id, OperationAction.RESUME);
		operations.removeDrone(id, MEMBER);
		operations.transition(id, OperationAction.COMPLETE);

		assertThat(log(id)).extracting(OperationEventDto::type, OperationEventDto::droneId, OperationEventDto::summary)
				.containsExactly(
						tuple(OperationEventType.DRONE_JOINED, MEMBER, "IHA-9201 operasyona eklendi (yedek)"),
						tuple(OperationEventType.STATUS_CHANGED, null, "Operasyon başlatıldı"),
						tuple(OperationEventType.STATUS_CHANGED, null, "Operasyon duraklatıldı"),
						tuple(OperationEventType.STATUS_CHANGED, null, "Operasyon devam ettirildi"),
						tuple(OperationEventType.DRONE_LEFT, MEMBER, "IHA-9201 operasyondan çıkarıldı"),
						tuple(OperationEventType.STATUS_CHANGED, null, "Operasyon tamamlandı"));
		assertThat(log(id)).extracting(OperationEventDto::severity).containsOnly(OperationEventSeverity.INFO);
		assertThat(log(id)).extracting(OperationEventDto::droneLabel)
				.containsExactly("IHA-9201", null, null, null, "IHA-9201", null);
	}

	@Test
	void anEventWrittenBeforeTheSeverityExistedIsInfo() {
		long id = create();
		// As V11 wrote it: no severity column yet.
		jdbcTemplate.update("INSERT INTO operation_event (operation_id, at, type, drone_id, summary) "
				+ "VALUES (?, now(), 'NOTE', 7, 'Eski olay')", id);

		assertThat(log(id)).singleElement().satisfies(event -> {
			assertThat(event.severity()).isEqualTo(OperationEventSeverity.INFO);
			assertThat(event.droneLabel()).isEqualTo("IHA-7");
		});
	}

	@Test
	void aRefusedTransitionIsNotLogged() {
		long id = create();
		assertThatThrownBy(() -> operations.transition(id, OperationAction.PAUSE))
				.isInstanceOf(OperationStateException.class);
		assertThat(log(id)).isEmpty();
	}

	@Test
	void theDronesNothingWasSentToAreLoggedWithTheirReason() {
		long id = create();
		operationCommands.addDrone(id, new OperationDroneRequestDto(MEMBER, null));
		operationCommands.start(approved(id));
		when(liveStates.find(MEMBER)).thenReturn(Optional.empty());
		operationCommands.pause(id);
		eventPublisher.publishEvent(new OperationDroneResultEvent(id,
				OperationDroneResultDto.deferred(MEMBER, CommandType.RTL, OperationCommandService.UPLOAD_RUNNING)));

		// Adding to a PLANNED operation is not a change its drones take part in: no result is logged.
		assertThat(summaries(id)).containsExactly("IHA-9201 operasyona eklendi (yedek)", "Operasyon başlatıldı",
				"IHA-9201 atlandı: Operasyonda görevi yok", "Operasyon duraklatıldı",
				"IHA-9201: Bekle reddedildi: İHA'dan hiç veri alınmadı",
				"IHA-9201: Eve dön ertelendi: Görev yüklemesi sürüyor; bitince İHA bekletilecek");
		assertThat(log(id)).filteredOn(event -> event.type() == OperationEventType.COMMAND_RESULT).hasSize(3)
				.allSatisfy(event -> assertThat(event.refId()).isNull())
				.extracting(OperationEventDto::severity)
				.containsExactly(OperationEventSeverity.WARN, OperationEventSeverity.ERROR, OperationEventSeverity.WARN);
	}

	@Test
	void aRestartIsNotedInTheRunningOperationsOnly() throws Exception {
		long active = running(MEMBER);
		long planned = create();
		long ended = create();
		operations.transition(approved(ended), OperationAction.START);
		operations.transition(ended, OperationAction.ABORT);

		recorder.onApplicationReady();

		assertThat(log(active)).last().satisfies(event -> {
			assertThat(event.type()).isEqualTo(OperationEventType.NOTE);
			assertThat(event.summary()).isEqualTo("Sunucu yeniden başladı");
		});
		assertThat(log(planned)).isEmpty();
		assertThat(summaries(ended)).doesNotContain("Sunucu yeniden başladı");
		verify(commandPublisher, never()).publish(any());
	}

	// --- Commands ----------------------------------------------------------------------

	@Test
	void aCommandAndItsResultsGoToTheDronesOperation() {
		long id = running(MEMBER);
		long other = running(OUTSIDER);

		CommandDto rtl = commands.issue(MEMBER, CommandType.RTL, null, "Not");
		result(rtl, "ACCEPTED", "MAV_CMD_NAV_RETURN_TO_LAUNCH accepted");
		CommandDto loiter = commands.issue(MEMBER, CommandType.LOITER, null);
		result(loiter, "REJECTED", "MAV_CMD_DO_SET_MODE refused by the aircraft: DENIED");
		CommandDto resume = commands.issue(MEMBER, CommandType.RESUME_MISSION, null);
		result(resume, "TIMEOUT", "no COMMAND_ACK within 3.0 s");

		List<OperationEventDto> log = since(id);
		assertThat(log).extracting(OperationEventDto::type).containsExactly(OperationEventType.COMMAND,
				OperationEventType.COMMAND_RESULT, OperationEventType.COMMAND, OperationEventType.COMMAND_RESULT,
				OperationEventType.COMMAND, OperationEventType.COMMAND_RESULT);
		assertThat(log).extracting(OperationEventDto::refId).containsExactly(rtl.id().toString(), rtl.id().toString(),
				loiter.id().toString(), loiter.id().toString(), resume.id().toString(), resume.id().toString());
		assertThat(log).allSatisfy(event -> assertThat(event.droneId()).isEqualTo(MEMBER));
		assertThat(log).allSatisfy(event -> assertThat(event.droneLabel()).isEqualTo("IHA-9201"));
		assertThat(log).extracting(OperationEventDto::severity).containsExactly(OperationEventSeverity.INFO,
				OperationEventSeverity.INFO, OperationEventSeverity.INFO, OperationEventSeverity.ERROR,
				OperationEventSeverity.INFO, OperationEventSeverity.ERROR);
		assertThat(log.get(0).summary()).isEqualTo("IHA-9201: Eve dön komutu verildi (Not)");
		assertThat(log.get(1).summary()).isEqualTo("IHA-9201: Eve dön kabul edildi");
		assertThat(log.get(3).summary())
				.startsWith("IHA-9201: Bekle reddedildi: Mod değişikliği otopilot tarafından reddedildi");
		assertThat(log.get(5).summary())
				.startsWith("IHA-9201: Göreve devam zaman aşımı: Otopilottan 3.0 sn içinde cevap gelmedi");
		assertThat(since(other)).isEmpty();
	}

	@Test
	void aCommandThatCouldNotBePublishedIsLoggedAsFailed() throws Exception {
		long id = running(MEMBER);
		doThrow(new CommandPublishException("no queue")).when(commandPublisher).publish(any());

		commands.issue(MEMBER, CommandType.RTL, null);

		assertThat(since(id)).extracting(OperationEventDto::summary).satisfiesExactly(
				issued -> assertThat(issued).isEqualTo("IHA-9201: Eve dön komutu verildi"),
				failed -> assertThat(failed)
						.startsWith("IHA-9201: Eve dön başarısız: Komut kenar adaptörüne gönderilemedi"));
		assertThat(since(id)).extracting(OperationEventDto::severity)
				.containsExactly(OperationEventSeverity.INFO, OperationEventSeverity.ERROR);
	}

	@Test
	void nothingIsLoggedForADroneThatIsInNoRunningOperation() {
		long running = running(MEMBER);
		long planned = create();
		operations.addDrone(planned, new OperationDroneRequestDto(OUTSIDER, null));
		int before = eventRows();

		result(commands.issue(OUTSIDER, CommandType.RTL, null), "ACCEPTED", "ok");
		AlarmDto alarm = alarms.raise(OUTSIDER, battery(AlarmSeverity.WARNING), Instant.now());
		alarms.acknowledge(alarm.id());
		alarms.clear(alarm.id(), Instant.now());

		assertThat(eventRows()).isEqualTo(before);
		assertThat(since(running)).isEmpty();
	}

	@Test
	void theRtlOfAnAbortIsLoggedThoughTheOperationHasEnded() {
		long id = running(MEMBER);

		UUID rtl = operationCommands.abort(id).results().getFirst().commandId();
		result(commands.find(rtl), "ACCEPTED", "ok");
		// No longer the operation's business.
		result(commands.issue(MEMBER, CommandType.LOITER, null), "ACCEPTED", "ok");
		alarms.raise(MEMBER, battery(AlarmSeverity.WARNING), Instant.now());

		assertThat(since(id)).extracting(OperationEventDto::summary).containsExactly("Operasyon iptal edildi",
				"IHA-9201: Eve dön komutu verildi (Operasyon iptal edildi: Şafak)", "IHA-9201: Eve dön kabul edildi");
	}

	@Test
	void aLateResultGoesWhereItsCommandWasLogged() {
		long first = running(MEMBER);
		CommandDto command = commands.issue(MEMBER, CommandType.LOITER, null);
		operations.transition(first, OperationAction.COMPLETE);
		long second = running(MEMBER);

		result(command, "ACCEPTED", "ok");

		assertThat(summaries(first)).last().isEqualTo("IHA-9201: Bekle kabul edildi");
		assertThat(since(second)).isEmpty();
	}

	// --- Alarms ------------------------------------------------------------------------

	@Test
	void anAlarmIsLoggedOnceForEachThingThatHappensToIt() {
		long id = running(MEMBER);
		Instant now = Instant.now();
		AlarmDto alarm = alarms.raise(MEMBER, battery(AlarmSeverity.WARNING), now);
		// Not flying, so that the critical battery sends no RTL.
		when(liveStates.find(MEMBER)).thenReturn(Optional.empty());
		alarms.updateSeverity(alarm.id(), battery(AlarmSeverity.CRITICAL), now.plusSeconds(1));
		alarms.updateSeverity(alarm.id(), battery(AlarmSeverity.WARNING), now.plusSeconds(2));
		alarms.updateSeverity(alarm.id(), battery(AlarmSeverity.CRITICAL), now.plusSeconds(3));
		alarms.appendMessage(alarm.id(), " · ek");
		alarms.acknowledge(alarm.id());
		alarms.acknowledge(alarm.id());
		alarms.clear(alarm.id(), now.plusSeconds(4));

		assertThat(since(id)).extracting(OperationEventDto::summary).containsExactly("IHA-9201: Uyarı: Batarya WARNING",
				"IHA-9201: Alarm kritik seviyeye yükseldi: Batarya CRITICAL",
				"IHA-9201: Alarm onaylandı: Batarya CRITICAL · ek", "IHA-9201: Alarm kapandı: Batarya CRITICAL · ek");
		assertThat(since(id)).allSatisfy(event -> {
			assertThat(event.type()).isEqualTo(OperationEventType.ALARM);
			assertThat(event.droneId()).isEqualTo(MEMBER);
			assertThat(event.refId()).isEqualTo(alarm.id().toString());
			assertThat(event.severity()).isEqualTo(OperationEventSeverity.INFO);
		});
	}

	@Test
	void aPairInOneOperationIsOneRowForEachThingThatHappens() {
		long id = running(MEMBER);
		operations.addDrone(id, new OperationDroneRequestDto(OUTSIDER, null));
		int before = log(id).size();
		Instant now = Instant.now();
		AlarmDto alarm = alarms.raise(MEMBER, OUTSIDER, collision(AlarmSeverity.WARNING), now);
		alarms.updateSeverity(alarm.id(), collision(AlarmSeverity.CRITICAL), now.plusSeconds(1));
		alarms.updateSeverity(alarm.id(), collision(AlarmSeverity.WARNING), now.plusSeconds(2));
		alarms.updateSeverity(alarm.id(), collision(AlarmSeverity.CRITICAL), now.plusSeconds(3));
		alarms.acknowledge(alarm.id());
		alarms.clear(alarm.id(), now.plusSeconds(4));

		assertThat(log(id).stream().skip(before)).extracting(OperationEventDto::droneId, OperationEventDto::summary)
				.containsExactly(
						tuple(MEMBER, "IHA-9201 ↔ IHA-9202: Çarpışma riski oluştu: Yakın WARNING"),
						tuple(MEMBER, "IHA-9201 ↔ IHA-9202: Çarpışma riski kritik: Yakın CRITICAL"),
						tuple(MEMBER, "IHA-9201 ↔ IHA-9202: Alarm onaylandı: Yakın CRITICAL"),
						tuple(MEMBER, "IHA-9201 ↔ IHA-9202: Alarm kapandı: Yakın CRITICAL"));
	}

	@Test
	void aPairInTwoOperationsIsLoggedInBoth() {
		long first = running(MEMBER);
		long second = running(OUTSIDER);

		AlarmDto alarm = alarms.raise(MEMBER, OUTSIDER, collision(AlarmSeverity.CRITICAL), Instant.now());

		assertThat(since(first)).extracting(OperationEventDto::droneId, OperationEventDto::summary)
				.containsExactly(tuple(MEMBER, "IHA-9201 ↔ IHA-9202: Çarpışma riski oluştu (kritik): Yakın CRITICAL"));
		assertThat(since(second)).extracting(OperationEventDto::droneId, OperationEventDto::refId)
				.containsExactly(tuple(OUTSIDER, alarm.id().toString()));
		// The pair's alarm is one of both drones (peer_drone_id), also in the alarm list.
		assertThat(alarms.find(new AlarmQuery(true, OUTSIDER, 10))).extracting(AlarmDto::id, AlarmDto::peerDroneId)
				.containsExactly(tuple(alarm.id(), OUTSIDER));
	}

	@Test
	void theAlarmComesBeforeTheLandItCauses() {
		long id = running(MEMBER);
		// Over its home, far from any zone: the critical battery lands it at once (CriticalBatteryLanding).
		when(liveStates.find(anyInt())).thenReturn(Optional.of(drone().id(MEMBER).mode("AUTO").armed(true).altRel(100.0)
				.at(0.5, 0.5).home(0.5, 0.5).state()));

		alarms.raise(MEMBER, battery(AlarmSeverity.CRITICAL), Instant.now());

		assertThat(since(id)).extracting(OperationEventDto::type)
				.containsExactly(OperationEventType.ALARM, OperationEventType.COMMAND);
	}

	// --- A failing log -----------------------------------------------------------------

	@Test
	void aFailingLogDisturbsNeitherCommandsNorAlarmsNorOperations() throws Exception {
		long id = running(MEMBER);
		doThrow(new IllegalStateException("log")).when(events).add(anyLong(), any(), any(), any(), any(), anyString());

		CommandDto command = commands.issue(MEMBER, CommandType.RTL, null);
		result(command, "ACCEPTED", "ok");
		AlarmDto alarm = alarms.raise(MEMBER, battery(AlarmSeverity.WARNING), Instant.now());
		assertThat(alarms.acknowledge(alarm.id()).acknowledged()).isTrue();
		assertThat(alarms.clear(alarm.id(), Instant.now()).active()).isFalse();
		List<OperationDroneResultDto> results = operationCommands.pause(id).results();

		ArgumentCaptor<CommandMessageDto> sent = ArgumentCaptor.forClass(CommandMessageDto.class);
		verify(commandPublisher, atLeast(1)).publish(sent.capture());
		assertThat(sent.getAllValues().getFirst().commandId()).isEqualTo(command.id());
		assertThat(commands.find(command.id()).status()).isEqualTo(CommandStatus.ACCEPTED);
		assertThat(results).hasSize(1);
		assertThat(operations.find(id).status()).isEqualTo(OperationStatus.PAUSED);
		assertThat(since(id)).isEmpty();
	}

	/** The same with an error of the database itself: the operation the event belongs to does not exist. */
	@Test
	void aDatabaseErrorInTheLogDoesNotStopTheCommand() throws Exception {
		// The foreign key error is the point of this test: it is asserted here and kept out of the test log, where it
		// would read as a fault of the application.
		CommandDto command;
		ListAppender<ILoggingEvent> logged = new ListAppender<>();
		Logger recorder = (Logger) LoggerFactory.getLogger(OperationEventRecorder.class);
		Logger hibernate = (Logger) LoggerFactory.getLogger("org.hibernate");
		Level hibernateLevel = hibernate.getLevel();
		logged.start();
		recorder.addAppender(logged);
		recorder.setAdditive(false);
		hibernate.setLevel(Level.OFF);
		try {
			command = OperationCommandScope.call(Long.MAX_VALUE, () -> commands.issue(MEMBER, CommandType.RTL, null));
		} finally {
			hibernate.setLevel(hibernateLevel);
			recorder.setAdditive(true);
			recorder.detachAppender(logged);
		}

		assertThat(logged.list).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.ERROR);
			assertThat(event.getFormattedMessage()).startsWith("Could not write to the operation log");
			assertThat(event.getThrowableProxy().getMessage()).contains("operation_event_operation_id_fkey");
		});
		verify(commandPublisher).publish(any());
		assertThat(commands.find(command.id()).status()).isEqualTo(CommandStatus.PENDING);
	}

	// --- Reading and WebSocket ---------------------------------------------------------

	@Test
	void theLogIsReadNewestFirstUpToTheLimit() {
		long id = running(MEMBER);
		operations.transition(id, OperationAction.PAUSE);

		assertThat(events.find(id, 2)).extracting(OperationEventDto::summary)
				.containsExactly("Operasyon duraklatıldı", "Operasyon başlatıldı");
		assertThat(events.find(id, null)).hasSize(3);
		assertThat(events.find(id, 1000)).hasSize(3);
		for (int limit : List.of(0, -1, 1001)) {
			assertThatThrownBy(() -> events.find(id, limit)).isInstanceOf(InvalidOperationQueryException.class)
					.hasMessageContaining("1000");
		}
		assertThatThrownBy(() -> events.find(Long.MAX_VALUE, null)).isInstanceOf(OperationNotFoundException.class);
	}

	@Test
	void changesAndEventsAreBroadcast() {
		clearInvocations(messagingTemplate);
		OperationDto operation = operations.create(new OperationRequestDto("Şafak", null));
		created.add(operation.id());
		OperationDto edited = operations.update(operation.id(), new OperationRequestDto("Alaca", null));
		OperationDto joined = operations.addDrone(operation.id(), new OperationDroneRequestDto(MEMBER, null));
		OperationEventDto event = log(operation.id()).getFirst();
		operations.delete(operation.id());

		ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
		verify(messagingTemplate, atLeast(1)).convertAndSend(eq("/topic/operations"), sent.capture());
		assertThat(sent.getAllValues()).containsExactly(new OperationMessageDto(operation),
				new OperationMessageDto(edited), new OperationMessageDto(joined), new OperationEventMessageDto(event),
				new OperationDeletedMessageDto(operation.id()));
		assertThat(eventRows(operation.id())).isZero();
	}

	// --- helpers -----------------------------------------------------------------------

	private long create() {
		long id = operations.create(new OperationRequestDto("Şafak", null)).id();
		created.add(id);
		return id;
	}

	/** An ACTIVE operation with the drone as a spare; its log has two events. */
	private long running(int droneId) {
		long id = create();
		operations.addDrone(id, new OperationDroneRequestDto(droneId, null));
		operations.transition(approved(id), OperationAction.START);
		return id;
	}

	/** Oldest first. */
	private List<OperationEventDto> log(long id) {
		return events.find(id, null).reversed();
	}

	private List<String> summaries(long id) {
		return log(id).stream().map(OperationEventDto::summary).toList();
	}

	/** The log after the two events of running(). */
	private List<OperationEventDto> since(long id) {
		return log(id).stream().skip(2).toList();
	}

	private int eventRows() {
		return jdbcTemplate.queryForObject("SELECT count(*) FROM operation_event", Integer.class);
	}

	private int eventRows(long id) {
		return jdbcTemplate.queryForObject("SELECT count(*) FROM operation_event WHERE operation_id = ?", Integer.class, id);
	}

	private void result(CommandDto command, String status, String detail) {
		commands.applyResult(new CommandResultMessageDto(1, command.id(), command.droneId(), status, detail, Instant.now()));
	}

	private static AlarmCondition battery(AlarmSeverity severity) {
		return new AlarmCondition(AlarmType.LOW_BATTERY, severity, "Batarya " + severity);
	}

	private static AlarmCondition collision(AlarmSeverity severity) {
		return new AlarmCondition(AlarmType.COLLISION_RISK, severity, "Yakın " + severity);
	}

	/** Approves without the log rows of submit and approve. */
	private long approved(long id) {
		jdbcTemplate.update("UPDATE operation SET status = 'ONAYLANDI' WHERE id = ? AND status = 'PLANNED'", id);
		return id;
	}

}
