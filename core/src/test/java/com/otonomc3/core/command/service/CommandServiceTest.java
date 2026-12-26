package com.otonomc3.core.command.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.dto.CommandMessageDto;
import com.otonomc3.core.command.dto.CommandResultMessageDto;
import com.otonomc3.core.command.mapper.CommandMapperImpl;
import com.otonomc3.core.command.mapper.CommandParamsCodec;
import com.otonomc3.core.command.messaging.CommandPublishException;
import com.otonomc3.core.command.messaging.CommandPublisher;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.config.CommandProperties;
import com.otonomc3.core.config.MissionProperties;
import com.otonomc3.core.config.SimProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.DroneNotFoundException;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.Telemetry;
import com.otonomc3.core.landing.service.LandingBlockedException;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingService;
import com.otonomc3.core.mission.service.DroneMissionService;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.geofence.service.GeofenceChecker;
import com.otonomc3.core.geofence.service.GeofenceStatus;
import com.otonomc3.core.route.service.RouteBlockedException;
import com.otonomc3.core.route.service.RoutePlan;
import com.otonomc3.core.route.service.RouteService;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class CommandServiceTest {

	private static final Instant T0 = Instant.parse("2026-11-05T12:00:00Z");
	private static final LandingPlan QUEUE = new LandingPlan(38.6125, 39.285, LandingPlan.HomeSource.AUTOPILOT,
			38.6017, 39.285, 60, 0);
	private static final Map<String, Object> QUEUE_PARAMS = Map.of("approach", List.of(38.6017, 39.285, 60.0),
			"land", List.of(38.6125, 39.285));

	@Mock
	private CommandRepository repository;

	@Mock
	private CommandPublisher publisher;

	@Mock
	private DroneLiveStateService liveStateService;

	@Mock
	private SimpMessageSendingOperations messagingTemplate;

	@Mock
	private GeofenceChecker geofenceChecker;

	@Mock
	private ApplicationEventPublisher eventPublisher;

	@Mock
	private RouteService routeService;

	/** No assigned mission to upload again unless a test says otherwise. */
	@Mock
	private DroneMissionService droneMissionService;

	@Mock
	private LandingService landingService;

	/** In-memory stand-in for the table, driven by the repository mock. */
	private final Map<UUID, CommandEntity> table = new HashMap<>();
	private StepClock clock;

	@BeforeEach
	void setUp() {
		clock = new StepClock(T0);
		lenient().when(repository.save(any())).thenAnswer(invocation -> {
			CommandEntity entity = invocation.getArgument(0);
			table.put(entity.getId(), entity);
			return entity;
		});
		lenient().when(repository.findById(any())).thenAnswer(invocation -> Optional.ofNullable(table.get(invocation.getArgument(0))));
		lenient().when(repository.existsById(any())).thenAnswer(invocation -> table.containsKey(invocation.<UUID>getArgument(0)));
		lenient().when(repository.complete(any(), any(), any(), any(), anyCollection())).thenAnswer(invocation -> {
			CommandEntity entity = table.get(invocation.<UUID>getArgument(0));
			Collection<CommandStatus> from = invocation.getArgument(4);
			if (entity == null || !from.contains(entity.getStatus())) {
				return 0;
			}
			entity.setStatus(invocation.getArgument(1));
			entity.setDetail(invocation.getArgument(2));
			entity.setCompletedAt(invocation.getArgument(3));
			return 1;
		});
		lenient().when(repository.findIdsByStatusIssuedBefore(any(), any())).thenAnswer(invocation -> table.values().stream()
				.filter(e -> e.getStatus() == invocation.getArgument(0))
				.filter(e -> e.getIssuedAt().isBefore(invocation.getArgument(1)))
				.map(CommandEntity::getId)
				.toList());
		lenient().when(liveStateService.find(1)).thenReturn(Optional.of(state(1, LinkStatus.ONLINE)));
		// The landing sequence of ROUTE / MISSION_UPLOAD: a known home unless a test says otherwise.
		lenient().when(landingService.planQueue(any())).thenReturn(Optional.of(QUEUE));
		// A clear straight line unless a test says otherwise.
		lenient().when(routeService.plan(any(), anyDouble(), anyDouble())).thenAnswer(invocation -> new RoutePlan(true,
				List.of(List.of(invocation.<Double>getArgument(1), invocation.<Double>getArgument(2))), 1000, List.of()));
	}

	private CommandService service(boolean simEnabled) {
		return service(simEnabled, MissionProperties.defaults());
	}

	private CommandService service(boolean simEnabled, MissionProperties missionProperties) {
		return new CommandService(repository, publisher, liveStateService, geofenceChecker, routeService,
				droneMissionService, landingService, messagingTemplate,
				eventPublisher, JsonMapper.builder().build(), clock,
				new CommandProperties(Duration.ofSeconds(12), Duration.ofSeconds(5)), new SimProperties(simEnabled),
				missionProperties, new FlightPhaseResolver(),
				new CommandMapperImpl(new CommandParamsCodec(JsonMapper.builder().build())));
	}

	// --- issuing ---------------------------------------------------------------------

	@Test
	void issueStoresPendingPublishesAndBroadcasts() throws Exception {
		CommandDto command = service(false).issue(1, CommandType.GOTO, Map.of("lat", 38.6063, "lon", 39.2914, "alt", 120));

		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);
		assertThat(command.issuedAt()).isEqualTo(T0);
		assertThat(command.params()).containsEntry("alt", 120.0);
		assertThat(table.get(command.id()).getParams())
				.isEqualTo("{\"lat\":38.6063,\"lon\":39.2914,\"alt\":120.0,\"altFrame\":\"TERRAIN\"}");
		assertThat(command.note()).isNull();

		ArgumentCaptor<CommandMessageDto> message = ArgumentCaptor.forClass(CommandMessageDto.class);
		verify(publisher).publish(message.capture());
		assertThat(message.getValue().schemaVersion()).isEqualTo(1);
		assertThat(message.getValue().commandId()).isEqualTo(command.id());
		assertThat(message.getValue().droneId()).isEqualTo(1);
		assertThat(message.getValue().type()).isEqualTo(CommandType.GOTO);
		assertThat(message.getValue().issuedAt()).isEqualTo(T0);
		verify(messagingTemplate).convertAndSend(eq("/topic/commands"), eq(command));
	}

	@Test
	void aCommandOfTheCoresUpkeepIsIssuedBySystemOthersByNoOne() throws Exception {
		Map<String, Object> fence = Map.of("version", "v1", "action", "RTL",
				"polygons", List.of(List.of(List.of(38.60, 39.20), List.of(38.61, 39.20), List.of(38.61, 39.21))));

		CommandDto upkeep = service(false).issueBySystem(1, CommandType.FENCE_UPLOAD, fence);
		CommandDto operator = service(false).issue(1, CommandType.FENCE_UPLOAD, fence);

		assertThat(upkeep.issuedBy()).isEqualTo(CommandService.SYSTEM);
		assertThat(table.get(upkeep.id()).getIssuedBy()).isEqualTo(CommandService.SYSTEM);
		assertThat(upkeep.status()).isEqualTo(CommandStatus.PENDING);
		assertThat(operator.issuedBy()).isNull();
		ArgumentCaptor<Object> issued = ArgumentCaptor.forClass(Object.class);
		verify(eventPublisher, times(2)).publishEvent(issued.capture());
		assertThat(issued.getAllValues()).containsExactly(new CommandIssuedEvent(upkeep), new CommandIssuedEvent(operator));
		verify(publisher, times(2)).publish(any());
	}

	@Test
	void aCommandOfTheCoresUpkeepGoesThroughTheSameChecks() {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, LinkStatus.STALE)));

		assertThatThrownBy(() -> service(false).issueBySystem(1, CommandType.FENCE_UPLOAD, Map.of("version", "v1",
				"action", "RTL", "polygons", List.of()))).isInstanceOf(DroneNotOnlineException.class);
		verifyNoInteractions(repository);
	}

	@Test
	void gotoWithAClearStraightLineStaysAGoto() throws Exception {
		CommandDto command = service(false).issue(1, CommandType.GOTO, Map.of("lat", 38.61, "lon", 39.29, "alt", 120));

		assertThat(command.type()).isEqualTo(CommandType.GOTO);
		verify(routeService).plan(any(), eq(38.61), eq(39.29));
	}

	@Test
	void gotoAcrossAZoneIsSentAsARouteWithTheGotoAltitude() throws Exception {
		when(routeService.plan(any(), anyDouble(), anyDouble())).thenReturn(new RoutePlan(false,
				List.of(List.of(38.605, 39.30), List.of(38.61, 39.29)), 2500, List.of("Kışla")));

		CommandDto command = service(false).issue(1, CommandType.GOTO, Map.of("lat", 38.61, "lon", 39.29, "alt", 120));

		assertThat(command.type()).isEqualTo(CommandType.ROUTE);
		// With how the adapter flies it (otonom.mission.*): above the terrain, WP_RADIUS 40, NAVL1_PERIOD 15;
		// and the landing sequence at the home.
		assertThat(command.params()).isEqualTo(Map.of("waypoints",
				List.of(List.of(38.605, 39.30, 120.0), List.of(38.61, 39.29, 120.0)),
				"altFrame", "TERRAIN", "wpRadius", 40.0, "l1Period", 15.0, "landing", QUEUE_PARAMS));
		ArgumentCaptor<CommandMessageDto> message = ArgumentCaptor.forClass(CommandMessageDto.class);
		verify(publisher).publish(message.capture());
		assertThat(message.getValue().type()).isEqualTo(CommandType.ROUTE);
	}

	@Test
	void gotoWithoutSafeRouteIsRefusedAndNotStored() throws Exception {
		when(routeService.plan(any(), anyDouble(), anyDouble()))
				.thenThrow(new RouteBlockedException(RouteBlockedException.Reason.NO_ROUTE, List.of()));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.GOTO, Map.of("lat", 38.61, "lon", 39.29, "alt", 120)))
				.isInstanceOf(RouteBlockedException.class).hasMessage("Güvenli rota bulunamadı");
		verify(publisher, never()).publish(any());
		assertThat(table).isEmpty();
	}

	@Test
	void routeParamsAreValidated() {
		assertThatThrownBy(() -> service(false).issue(1, CommandType.ROUTE, Map.of("waypoints", List.of())))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("waypoints");
		assertThatThrownBy(() -> service(false).issue(1, CommandType.ROUTE,
				Map.of("waypoints", List.of(List.of(38.6, 39.3, 10)))))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("alt between 30 and 500");
	}

	@Test
	void resumeMissionWithoutAssignedMissionToReloadStaysAResume() throws Exception {
		CommandDto command = service(false).issue(1, CommandType.RESUME_MISSION, null);

		assertThat(command.type()).isEqualTo(CommandType.RESUME_MISSION);
		assertThat(command.params()).isEmpty();
		verify(droneMissionService).resumeUpload(1);
	}

	@Test
	void resumeMissionUploadsTheAssignedMissionAgainFromItsLastSeq() throws Exception {
		when(droneMissionService.resumeUpload(1)).thenReturn(Optional.of(Map.of(
				"waypoints", List.of(List.of(38.61, 39.28, 100), List.of(38.62, 39.29, 100), List.of(38.63, 39.30, 120)),
				"loop", true, "startSeq", 3)));

		CommandDto command = service(false).issue(1, CommandType.RESUME_MISSION, null);

		assertThat(command.type()).isEqualTo(CommandType.MISSION_UPLOAD);
		assertThat(command.params()).containsEntry("loop", true).containsEntry("startSeq", 3);
		ArgumentCaptor<CommandMessageDto> message = ArgumentCaptor.forClass(CommandMessageDto.class);
		verify(publisher).publish(message.capture());
		assertThat(message.getValue().type()).isEqualTo(CommandType.MISSION_UPLOAD);
		assertThat(message.getValue().params().get("waypoints")).isEqualTo(
				List.of(List.of(38.61, 39.28, 100.0), List.of(38.62, 39.29, 100.0), List.of(38.63, 39.30, 120.0)));
	}

	@Test
	void landIsPlannedByTheCoreWhateverTheRequestCarried() throws Exception {
		when(landingService.plan(any())).thenReturn(new LandingPlan(38.6125, 39.285,
				LandingPlan.HomeSource.AUTOPILOT, 38.6017, 39.285, 60, 0));

		CommandDto command = service(false).issue(1, CommandType.LAND,
				Map.of("approach", List.of(1, 2, 3), "land", List.of(4, 5)));

		assertThat(command.type()).isEqualTo(CommandType.LAND);
		assertThat(command.params()).isEqualTo(Map.of("approach", List.of(38.6017, 39.285, 60.0),
				"land", List.of(38.6125, 39.285), "altFrame", "TERRAIN"));
		ArgumentCaptor<CommandMessageDto> message = ArgumentCaptor.forClass(CommandMessageDto.class);
		verify(publisher).publish(message.capture());
		assertThat(message.getValue().params()).containsKeys("approach", "land");
	}

	@Test
	void blockedLandingIsRefusedAndNotStored() throws Exception {
		when(landingService.plan(any())).thenThrow(new LandingBlockedException(
				LandingBlockedException.Reason.APPROACH_BLOCKED, List.of("Şehit Astsubay Kışlası")));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.LAND, null))
				.isInstanceOf(LandingBlockedException.class)
				.hasMessage("Yaklaşma bacağı yasak bölgeden geçiyor: Şehit Astsubay Kışlası");
		verify(publisher, never()).publish(any());
		assertThat(table).isEmpty();
	}

	@Test
	void landIsRefusedOnTheGround() {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, false, 0.0)));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.LAND, null))
				.isInstanceOf(DroneOnGroundException.class);
		verify(landingService, never()).plan(any());
	}

	@Test
	void missionUploadParamsAreValidated() {
		List<List<Double>> two = List.of(List.of(38.6, 39.3, 100.0), List.of(38.61, 39.3, 100.0));
		assertThatThrownBy(() -> service(false).issue(1, CommandType.MISSION_UPLOAD,
				Map.of("waypoints", two, "startSeq", 3)))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("startSeq must be an integer between 1 and 2");
		assertThatThrownBy(() -> service(false).issue(1, CommandType.MISSION_UPLOAD,
				Map.of("waypoints", two, "loop", "yes")))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("loop");
		assertThat(CommandValidator.validate(CommandType.MISSION_UPLOAD, Map.of("waypoints", two)))
				.containsEntry("loop", false).containsEntry("startSeq", 1);
	}

	@Test
	void fenceUploadIsAllowedOnTheGroundAndNormalized() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, false, 0.0)));
		List<List<Double>> square = List.of(List.of(38.60, 39.30), List.of(38.60, 39.31), List.of(38.61, 39.31),
				List.of(38.61, 39.30), List.of(38.60, 39.30));

		CommandDto command = service(false).issue(1, CommandType.FENCE_UPLOAD,
				Map.of("version", "3fa2b4c1d9e07a65", "action", "RTL", "polygons", List.of(square)));

		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);
		assertThat(command.params()).containsEntry("version", "3fa2b4c1d9e07a65").containsEntry("action", "RTL");
		// The closing vertex is dropped: the fence protocol takes open rings.
		assertThat(command.params().get("polygons")).isEqualTo(List.of(square.subList(0, 4)));
		verify(publisher).publish(any());
	}

	@Test
	void invalidFenceUploadIsRejected() {
		List<List<Double>> triangle = List.of(List.of(38.60, 39.30), List.of(38.60, 39.31), List.of(38.61, 39.31));
		assertThatThrownBy(() -> service(false).issue(1, CommandType.FENCE_UPLOAD,
				Map.of("version", "v", "action", "LAND", "polygons", List.of(triangle))))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("action");
		assertThatThrownBy(() -> service(false).issue(1, CommandType.FENCE_UPLOAD,
				Map.of("version", "v", "action", "RTL", "polygons", List.of(triangle.subList(0, 2)))))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("at least 3");
		assertThatThrownBy(() -> service(false).issue(1, CommandType.FENCE_UPLOAD,
				Map.of("version", "v", "action", "RTL", "polygons", List.of(List.of(List.of(91.0, 39.3), List.of(38.6, 39.31),
						List.of(38.61, 39.31))))))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("[lat, lon]");
		assertThatThrownBy(() -> service(false).issue(1, CommandType.FENCE_UPLOAD,
				Map.of("action", "RTL", "polygons", List.of())))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("version");
	}

	@Test
	void finalStatusIsPublishedAsAnEvent() {
		CommandService service = service(false);
		CommandDto command = service.issue(1, CommandType.RTL, Map.of());

		service.applyResult(result(command.id(), "ACCEPTED", "ok", T0));

		ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
		verify(eventPublisher, times(2)).publishEvent(events.capture());
		assertThat(events.getAllValues().get(0)).isEqualTo(new CommandIssuedEvent(command));
		CommandDto completed = ((CommandCompletedEvent) events.getAllValues().get(1)).command();
		assertThat(completed.id()).isEqualTo(command.id());
		assertThat(completed.status()).isEqualTo(CommandStatus.ACCEPTED);
	}

	@Test
	void aFailingListenerDoesNotStopTheCommand() throws Exception {
		doThrow(new IllegalStateException("listener")).when(eventPublisher).publishEvent(any(Object.class));

		CommandDto command = service(false).issue(1, CommandType.RTL, Map.of());

		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);
		verify(publisher).publish(any());
	}

	@Test
	void publishFailureMakesTheCommandFailed() throws Exception {
		doThrow(new CommandPublishException("no queue is bound for command.1")).when(publisher).publish(any());

		CommandDto command = service(false).issue(1, CommandType.RTL, null);

		assertThat(command.status()).isEqualTo(CommandStatus.FAILED);
		assertThat(command.detail()).contains("no queue is bound");
		assertThat(command.completedAt()).isEqualTo(T0);
		ArgumentCaptor<CommandDto> broadcast = ArgumentCaptor.forClass(CommandDto.class);
		verify(messagingTemplate, times(2)).convertAndSend(eq("/topic/commands"), broadcast.capture());
		assertThat(broadcast.getAllValues()).extracting(CommandDto::status)
				.containsExactly(CommandStatus.PENDING, CommandStatus.FAILED);
	}

	@Test
	void simFaultIsForbiddenWhileSimulationIsDisabled() throws Exception {
		assertThatThrownBy(() -> service(false).issue(1, CommandType.FAULT_BATTERY_DRAIN, null))
				.isInstanceOf(SimDisabledException.class);

		verify(repository, never()).save(any());
		verify(publisher, never()).publish(any());
	}

	@Test
	void simFaultIsAllowedWhileSimulationIsEnabled() throws Exception {
		CommandDto command = service(true).issue(1, CommandType.FAULT_LINK_DROP, Map.of("seconds", 10));

		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);
		assertThat(command.params()).containsEntry("seconds", 10.0);
	}

	@Test
	void unknownDroneIsNotFound() {
		when(liveStateService.find(9)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service(false).issue(9, CommandType.RTL, null))
				.isInstanceOf(DroneNotFoundException.class);
	}

	@Test
	void droneThatIsNotOnlineIsAConflict() {
		when(liveStateService.find(2)).thenReturn(Optional.of(state(2, LinkStatus.STALE)));

		assertThatThrownBy(() -> service(false).issue(2, CommandType.RTL, null))
				.isInstanceOf(DroneNotOnlineException.class)
				.extracting("linkStatus").isEqualTo(LinkStatus.STALE);
		verify(repository, never()).save(any());
	}

	// --- on the ground ---------------------------------------------------------------

	private static final Map<String, Object> GOTO_PARAMS = Map.of("lat", 38.6063, "lon", 39.2914, "alt", 120);

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = { "GOTO", "LOITER", "RESUME_MISSION" })
	void flightCommandToDisarmedDroneIsAConflict(CommandType type) throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, false, 100.0)));

		assertThatThrownBy(() -> service(false).issue(1, type, type == CommandType.GOTO ? GOTO_PARAMS : null))
				.isInstanceOf(DroneOnGroundException.class)
				.hasMessage("İHA yerde, önce kalkış yapılmalı")
				.extracting("armed", "altRel").containsExactly(false, 100.0);
		verify(repository, never()).save(any());
		verify(publisher, never()).publish(any());
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = { "GOTO", "LOITER", "RESUME_MISSION" })
	void flightCommandBelowTenMetresIsAConflict(CommandType type) {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, true, 9.9)));

		assertThatThrownBy(() -> service(false).issue(1, type, type == CommandType.GOTO ? GOTO_PARAMS : null))
				.isInstanceOf(DroneOnGroundException.class);
		verify(repository, never()).save(any());
	}

	@Test
	void flightCommandAtTenMetresWhileArmedIsSent() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, true, 10.0)));

		assertThat(service(false).issue(1, CommandType.LOITER, null).status()).isEqualTo(CommandStatus.PENDING);
		verify(publisher).publish(any());
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = { "GOTO", "LOITER", "RESUME_MISSION", "LAND", "TAKEOFF", "DISARM" })
	void commandsToADroneInAnUnknownFlightPhaseAreAConflict(CommandType type) throws Exception {
		// Neither the armed state nor any height or speed is known.
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, null, null, null)));

		assertThatThrownBy(() -> service(false).issue(1, type, type == CommandType.GOTO ? GOTO_PARAMS : null))
				.isInstanceOf(CommandNotAllowedException.class)
				.hasMessage("İHA'nın uçuş durumu bilinmiyor");
		verify(repository, never()).save(any());
		verify(publisher, never()).publish(any());
	}

	@Test
	void rtlToADroneInAnUnknownFlightPhaseIsSent() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, null, null, null)));

		assertThat(service(false).issue(1, CommandType.RTL, null).status()).isEqualTo(CommandStatus.PENDING);
	}

	@Test
	void rtlIsSentToADroneOnTheGround() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, false, 0.0)));

		assertThat(service(false).issue(1, CommandType.RTL, null).status()).isEqualTo(CommandStatus.PENDING);
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = { "FAULT_LINK_DROP_OFF" })
	void linkDropOffIsSentToADroneThatIsNotOnline(CommandType type) throws Exception {
		// The drop itself makes the drone STALE, then LOST; ending it early must still be possible.
		for (LinkStatus link : List.of(LinkStatus.STALE, LinkStatus.LOST)) {
			when(liveStateService.find(2)).thenReturn(Optional.of(state(2, link)));
			assertThat(service(true).issue(2, type, null).status()).isEqualTo(CommandStatus.PENDING);
		}
		verify(publisher, times(2)).publish(any());
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = { "FAULT_BATTERY_DRAIN_OFF", "FAULT_LOW_ALTITUDE_OFF",
			"FAULT_BATTERY_CAPACITY_OFF", "FAULT_LINK_DROP", "FAULT_RESET" })
	void otherSimFaultsNeedAnOnlineDrone(CommandType type) {
		when(liveStateService.find(2)).thenReturn(Optional.of(state(2, LinkStatus.STALE)));

		assertThatThrownBy(() -> service(true).issue(2, type, type == CommandType.FAULT_LINK_DROP
				? Map.of("seconds", 5) : null)).isInstanceOf(DroneNotOnlineException.class);
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = { "FAULT_BATTERY_DRAIN_OFF", "FAULT_LOW_ALTITUDE_OFF",
			"FAULT_LINK_DROP_OFF", "FAULT_BATTERY_CAPACITY_OFF" })
	void faultOffCommandsTakeNoParamsAndNeedTheSimulation(CommandType type) throws Exception {
		assertThat(type.isSimFault()).isTrue();
		assertThat(CommandValidator.validate(type, Map.of("enabled", true))).isEmpty();
		assertThatThrownBy(() -> service(false).issue(1, type, null)).isInstanceOf(SimDisabledException.class);

		CommandDto command = service(true).issue(1, type, null);
		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);
		assertThat(command.params()).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = { "FAULT_BATTERY_DRAIN", "FAULT_LOW_ALTITUDE", "FAULT_RESET",
			"FAULT_BATTERY_DRAIN_OFF", "FAULT_LOW_ALTITUDE_OFF", "FAULT_LINK_DROP_OFF", "FAULT_BATTERY_CAPACITY_OFF" })
	void simFaultsAreSentToADroneOnTheGround(CommandType type) throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, false, 0.0)));

		assertThat(service(true).issue(1, type, null).status()).isEqualTo(CommandStatus.PENDING);
	}

	// --- takeoff and disarm -----------------------------------------------------------

	@Test
	void takeoffFromTheGroundOutsideZonesIsSentWithDefaultAltitude() throws Exception {
		DroneLiveState grounded = state(1, false, 0.2, 0.0);
		when(liveStateService.find(1)).thenReturn(Optional.of(grounded));
		when(geofenceChecker.query(List.of(grounded), T0)).thenReturn(Map.of(1, GeofenceStatus.NONE));

		CommandDto command = service(false).issue(1, CommandType.TAKEOFF, null);

		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);
		assertThat(command.params()).isEqualTo(Map.of("alt", 60.0));
		ArgumentCaptor<CommandMessageDto> message = ArgumentCaptor.forClass(CommandMessageDto.class);
		verify(publisher).publish(message.capture());
		assertThat(message.getValue().type()).isEqualTo(CommandType.TAKEOFF);
		assertThat(message.getValue().params()).isEqualTo(Map.of("alt", 60.0));
	}

	@Test
	void takeoffWhileAirborneIsAConflict() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, true, 10.0, 22.0)));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.TAKEOFF, Map.of("alt", 80)))
				.isInstanceOf(DroneInFlightException.class)
				.hasMessage("İHA zaten havada")
				.extracting("armed", "altRel").containsExactly(true, 10.0);
		verify(geofenceChecker, never()).query(any(), any());
		verify(repository, never()).save(any());
		verify(publisher, never()).publish(any());
	}

	@Test
	void takeoffWhileArmedOnTheGroundOrDisarmedHighIsSent() throws Exception {
		// Armed but still below 10 m (e.g. on the runway), and disarmed with a stale altitude.
		for (DroneLiveState state : List.of(state(1, true, 9.9, 0.0), state(1, false, 50.0, 0.0))) {
			when(liveStateService.find(1)).thenReturn(Optional.of(state));
			when(geofenceChecker.query(any(), any())).thenReturn(Map.of(1, GeofenceStatus.NONE));

			assertThat(service(false).issue(1, CommandType.TAKEOFF, null).status()).isEqualTo(CommandStatus.PENDING);
		}
	}

	@Test
	void takeoffInsideANoFlyZoneIsAConflict() throws Exception {
		DroneLiveState grounded = state(1, false, 0.0, 0.0);
		when(liveStateService.find(1)).thenReturn(Optional.of(grounded));
		when(geofenceChecker.query(List.of(grounded), T0)).thenReturn(Map.of(1,
				new GeofenceStatus(List.of("Havalimanı", "Askeri alan"), List.of("Havalimanı", "Askeri alan"))));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.TAKEOFF, Map.of("alt", 60)))
				.isInstanceOf(TakeoffInNoFlyZoneException.class)
				.hasMessage("Kalkış noktası yasak bölgede: Havalimanı, Askeri alan")
				.extracting("zones").isEqualTo(List.of("Havalimanı", "Askeri alan"));
		verify(repository, never()).save(any());
		verify(publisher, never()).publish(any());
	}

	@Test
	void takeoffWithOnlyAPredictedZoneIsSent() throws Exception {
		DroneLiveState grounded = state(1, false, 0.0, 0.0);
		when(liveStateService.find(1)).thenReturn(Optional.of(grounded));
		when(geofenceChecker.query(List.of(grounded), T0))
				.thenReturn(Map.of(1, new GeofenceStatus(List.of(), List.of("Havalimanı"))));

		assertThat(service(false).issue(1, CommandType.TAKEOFF, null).status()).isEqualTo(CommandStatus.PENDING);
	}

	@Test
	void takeoffWithUnknownPositionIsSent() throws Exception {
		// Disarmed without a position: the checker leaves it out of its result.
		TelemetryMessageDto message = new TelemetryMessageDto(2, UUID.randomUUID(), 1, 1L, T0, null, null, null, null,
				new TelemetryMessageDto.Status("MANUAL", false));
		when(liveStateService.find(1)).thenReturn(Optional.of(new DroneLiveState(message, T0, Duration.ZERO,
				LinkStatus.ONLINE)));
		when(geofenceChecker.query(any(), any())).thenReturn(Map.of());

		assertThat(service(false).issue(1, CommandType.TAKEOFF, null).status()).isEqualTo(CommandStatus.PENDING);
	}

	@Test
	void takeoffAltitudeMustBeBetween30And300() {
		assertThat(CommandValidator.validate(CommandType.TAKEOFF, Map.of("alt", 30))).isEqualTo(Map.of("alt", 30.0));
		assertThat(CommandValidator.validate(CommandType.TAKEOFF, Map.of("alt", 300))).isEqualTo(Map.of("alt", 300.0));
		assertThat(CommandValidator.validate(CommandType.TAKEOFF, Map.of())).isEqualTo(Map.of("alt", 60.0));
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.TAKEOFF, Map.of("alt", 29.9)))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("alt must be between 30 and 300");
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.TAKEOFF, Map.of("alt", 301)))
				.isInstanceOf(InvalidCommandException.class);
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.TAKEOFF, Map.of("alt", "60")))
				.isInstanceOf(InvalidCommandException.class);
	}

	@Test
	void disarmOnTheGroundIsSent() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, true, 4.9, 2.9)));

		CommandDto command = service(false).issue(1, CommandType.DISARM, Map.of("force", true));

		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);
		assertThat(command.params()).isEmpty();
		verify(publisher).publish(any());
	}

	@Test
	void disarmAtFiveMetresIsAConflict() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, true, 5.0, 0.0)));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.DISARM, null))
				.isInstanceOf(DroneInFlightException.class)
				.hasMessage("İHA havadayken motor kapatılamaz")
				.extracting("altRel", "groundSpeed").containsExactly(5.0, 0.0);
		verify(repository, never()).save(any());
		verify(publisher, never()).publish(any());
	}

	@Test
	void disarmAtThreeMetresPerSecondIsAConflict() throws Exception {
		// Rolling on the runway: low, but moving.
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, true, 0.0, 3.0)));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.DISARM, null))
				.isInstanceOf(DroneInFlightException.class)
				.hasMessage("İHA havadayken motor kapatılamaz");
		verify(publisher, never()).publish(any());
	}

	@Test
	void disarmOfAnArmedDroneWithUnknownAltitudeAndSpeedIsAConflict() {
		// Armed, but nothing tells whether it stands on the ground: the phase is UNKNOWN.
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, true, null, null)));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.DISARM, null))
				.isInstanceOf(CommandNotAllowedException.class)
				.hasMessage("İHA'nın uçuş durumu bilinmiyor");
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = { "GOTO", "LOITER", "RESUME_MISSION" })
	void flightCommandsAreStillBlockedOnTheGround(CommandType type) {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, true, 0.0, 0.0)));

		assertThatThrownBy(() -> service(false).issue(1, type, type == CommandType.GOTO ? GOTO_PARAMS : null))
				.isInstanceOf(DroneOnGroundException.class)
				.hasMessage("İHA yerde, önce kalkış yapılmalı");
	}

	// --- flight phases (FlightPhaseResolver + CommandRules) ----------------------------

	@Test
	void loiterOverAValleyBelowHomeIsSent() throws Exception {
		// 60 m below the takeoff point, 250 m above the valley floor.
		when(liveStateService.find(1)).thenReturn(Optional.of(Telemetry.drone().armed(true).altRel(-60.0).agl(250.0)
				.groundSpeed(4.0).state()));

		assertThat(service(false).issue(1, CommandType.LOITER, null).status()).isEqualTo(CommandStatus.PENDING);
	}

	@Test
	void flightCommandWhileTakingOffIsAConflictWithTheReason() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(Telemetry.drone().mode("TAKEOFF").armed(true).altRel(25.0)
				.state()));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.GOTO, GOTO_PARAMS))
				.isInstanceOf(CommandNotAllowedException.class)
				.hasMessage("Kalkış sürüyor, İHA görev irtifasına çıkmadı");
		assertThatThrownBy(() -> service(false).issue(1, CommandType.TAKEOFF, null))
				.isInstanceOf(CommandNotAllowedException.class)
				.hasMessage("Kalkış zaten sürüyor");
		verify(publisher, never()).publish(any());
	}

	@Test
	void flightCommandWhileLandingIsAConflictButRtlGoes() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(Telemetry.drone().mode("QLAND").armed(true).altRel(40.0)
				.state()));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.LOITER, null))
				.isInstanceOf(CommandNotAllowedException.class).hasMessage("İHA iniş yapıyor");
		assertThat(service(false).issue(1, CommandType.RTL, null).status()).isEqualTo(CommandStatus.PENDING);
	}

	@Test
	void disarmOfADisarmedDroneIsAConflict() {
		when(liveStateService.find(1)).thenReturn(Optional.of(state(1, false, 0.0, 0.0)));

		assertThatThrownBy(() -> service(false).issue(1, CommandType.DISARM, null))
				.isInstanceOf(CommandNotAllowedException.class).hasMessage("Motorlar zaten kapalı");
	}

	@Test
	void callerNoteIsStoredBeforeTheCoresOwn() throws Exception {
		CommandDto command = service(false).issue(1, CommandType.RTL, null, "Otomatik");

		assertThat(command.note()).isEqualTo("Otomatik");
	}

	// --- validation ------------------------------------------------------------------

	@Test
	void gotoAltitudeMustBeBetween30And500() {
		assertThat(CommandValidator.validate(CommandType.GOTO, Map.of("lat", 0, "lon", 0, "alt", 30))).containsEntry("alt", 30.0);
		assertThat(CommandValidator.validate(CommandType.GOTO, Map.of("lat", 0, "lon", 0, "alt", 500))).containsEntry("alt", 500.0);
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.GOTO, Map.of("lat", 0, "lon", 0, "alt", 29.9)))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("alt must be between 30 and 500");
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.GOTO, Map.of("lat", 0, "lon", 0, "alt", 501)))
				.isInstanceOf(InvalidCommandException.class);
	}

	@Test
	void gotoNeedsValidCoordinates() {
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.GOTO, Map.of("lat", 91, "lon", 0, "alt", 100)))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("lat");
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.GOTO, Map.of("lat", 0, "lon", -181, "alt", 100)))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("lon");
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.GOTO, Map.of("lat", "38", "lon", 0, "alt", 100)))
				.isInstanceOf(InvalidCommandException.class).hasMessageContaining("lat (a number) is required");
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.GOTO, null))
				.isInstanceOf(InvalidCommandException.class);
	}

	@Test
	void linkDropSecondsMustBeBetween1And60() {
		assertThat(CommandValidator.validate(CommandType.FAULT_LINK_DROP, Map.of("seconds", 1))).containsEntry("seconds", 1.0);
		assertThat(CommandValidator.validate(CommandType.FAULT_LINK_DROP, Map.of("seconds", 60))).containsEntry("seconds", 60.0);
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.FAULT_LINK_DROP, Map.of("seconds", 0)))
				.isInstanceOf(InvalidCommandException.class);
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.FAULT_LINK_DROP, Map.of("seconds", 61)))
				.isInstanceOf(InvalidCommandException.class);
	}

	@Test
	void gpsLossNeedsBooleanAndExtraParamsAreDropped() {
		assertThat(CommandValidator.validate(CommandType.FAULT_GPS_LOSS, Map.of("enabled", true, "x", 1)))
				.isEqualTo(Map.of("enabled", true));
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.FAULT_GPS_LOSS, Map.of("enabled", "yes")))
				.isInstanceOf(InvalidCommandException.class);
		assertThat(CommandValidator.validate(CommandType.RTL, Map.of("ignored", 1))).isEmpty();
	}

	@Test
	void gpsSpoofNeedsBooleanLikeGpsLoss() {
		assertThat(CommandValidator.validate(CommandType.FAULT_GPS_SPOOF, Map.of("enabled", false, "x", 1)))
				.isEqualTo(Map.of("enabled", false));
		assertThatThrownBy(() -> CommandValidator.validate(CommandType.FAULT_GPS_SPOOF, Map.of()))
				.isInstanceOf(InvalidCommandException.class);
		assertThat(CommandType.FAULT_GPS_SPOOF.isSimFault()).isTrue();
	}

	// --- results ---------------------------------------------------------------------

	@Test
	void resultUpdatesStatusDetailAndCompletedAt() {
		CommandService service = service(false);
		CommandDto command = service.issue(1, CommandType.RTL, null);

		service.applyResult(result(command.id(), "ACCEPTED", "MAV_CMD_NAV_RETURN_TO_LAUNCH accepted", T0.plusMillis(400)));

		CommandEntity stored = table.get(command.id());
		assertThat(stored.getStatus()).isEqualTo(CommandStatus.ACCEPTED);
		assertThat(stored.getDetail()).isEqualTo("MAV_CMD_NAV_RETURN_TO_LAUNCH accepted");
		assertThat(stored.getCompletedAt()).isEqualTo(T0.plusMillis(400));
		ArgumentCaptor<CommandDto> broadcast = ArgumentCaptor.forClass(CommandDto.class);
		verify(messagingTemplate, times(2)).convertAndSend(eq("/topic/commands"), broadcast.capture());
		assertThat(broadcast.getAllValues().get(1).status()).isEqualTo(CommandStatus.ACCEPTED);
	}

	@Test
	void resultForUnknownCommandIsSkipped() {
		service(false).applyResult(result(UUID.randomUUID(), "ACCEPTED", "ok", T0));

		verify(messagingTemplate, never()).convertAndSend(anyString(), any(Object.class));
	}

	@Test
	void resultWithInvalidStatusIsSkipped() {
		CommandService service = service(false);
		CommandDto command = service.issue(1, CommandType.RTL, null);

		service.applyResult(result(command.id(), "DONE", "?", T0));
		service.applyResult(result(command.id(), "PENDING", "?", T0));

		assertThat(table.get(command.id()).getStatus()).isEqualTo(CommandStatus.PENDING);
	}

	@Test
	void finalStatusIsNotChangedByASecondResult() {
		CommandService service = service(false);
		CommandDto command = service.issue(1, CommandType.RTL, null);
		service.applyResult(result(command.id(), "REJECTED", "MAV_RESULT_DENIED", T0));

		service.applyResult(result(command.id(), "ACCEPTED", "late", T0.plusSeconds(1)));

		assertThat(table.get(command.id()).getStatus()).isEqualTo(CommandStatus.REJECTED);
	}

	// --- timeout ---------------------------------------------------------------------

	@Test
	void pendingCommandTimesOutAfter12Seconds() {
		CommandService service = service(false);
		CommandDto command = service.issue(1, CommandType.RTL, null);

		clock.set(T0.plusSeconds(12));
		service.timeoutStale();
		assertThat(table.get(command.id()).getStatus()).isEqualTo(CommandStatus.PENDING);

		clock.set(T0.plusMillis(12_001));
		service.timeoutStale();
		CommandEntity stored = table.get(command.id());
		assertThat(stored.getStatus()).isEqualTo(CommandStatus.TIMEOUT);
		assertThat(stored.getDetail()).contains("12 s");
		assertThat(stored.getCompletedAt()).isEqualTo(T0.plusMillis(12_001));
	}

	@Test
	void finishedCommandsDoNotTimeOut() {
		CommandService service = service(false);
		CommandDto command = service.issue(1, CommandType.RTL, null);
		service.applyResult(result(command.id(), "ACCEPTED", "ok", T0.plusSeconds(1)));

		clock.set(T0.plusSeconds(60));
		service.timeoutStale();

		assertThat(table.get(command.id()).getStatus()).isEqualTo(CommandStatus.ACCEPTED);
	}

	@Test
	void lateResultReplacesTimeout() {
		CommandService service = service(false);
		CommandDto command = service.issue(1, CommandType.RTL, null);
		clock.set(T0.plusSeconds(13));
		service.timeoutStale();

		service.applyResult(result(command.id(), "ACCEPTED", "MAV_CMD_NAV_RETURN_TO_LAUNCH accepted", T0.plusSeconds(14)));

		assertThat(table.get(command.id()).getStatus()).isEqualTo(CommandStatus.ACCEPTED);
	}

	// --- listing ---------------------------------------------------------------------

	@Test
	void limitMustBeBetween1And500() {
		assertThatThrownBy(() -> service(false).findByDrone(1, 0)).isInstanceOf(InvalidCommandException.class);
		assertThatThrownBy(() -> service(false).findByDrone(1, 501)).isInstanceOf(InvalidCommandException.class);
		when(repository.findByDroneIdOrderByIssuedAtDescIdDesc(eq(1), any())).thenReturn(List.of());
		assertThat(service(false).findByDrone(1, null)).isEmpty();
	}

	@Test
	void unknownCommandIsNotFound() {
		assertThatThrownBy(() -> service(false).find(UUID.randomUUID())).isInstanceOf(CommandNotFoundException.class);
	}

	private static CommandResultMessageDto result(UUID commandId, String status, String detail, Instant completedAt) {
		return new CommandResultMessageDto(1, commandId, 1, status, detail, completedAt);
	}

	/** ONLINE, with the given armed state and relative altitude. */
	private static DroneLiveState state(int droneId, Boolean armed, Double altRel) {
		TelemetryMessageDto message = new TelemetryMessageDto(2, UUID.randomUUID(), droneId, 1L, T0,
				new TelemetryMessageDto.Position(38.6, 39.3, 990.0, altRel, 90.0), null, null, null,
				new TelemetryMessageDto.Status("GUIDED", armed));
		return new DroneLiveState(message, T0, Duration.ZERO, LinkStatus.ONLINE);
	}

	/** ONLINE, with the given armed state, relative altitude and ground speed. */
	private static DroneLiveState state(int droneId, Boolean armed, Double altRel, Double groundSpeed) {
		TelemetryMessageDto message = new TelemetryMessageDto(2, UUID.randomUUID(), droneId, 1L, T0,
				new TelemetryMessageDto.Position(38.6, 39.3, 990.0, altRel, 90.0),
				new TelemetryMessageDto.Velocity(groundSpeed, null, null), null, null,
				new TelemetryMessageDto.Status("MANUAL", armed));
		return new DroneLiveState(message, T0, Duration.ZERO, LinkStatus.ONLINE);
	}

	/**
	 * Armed and 120 m above the ground (AIRBORNE), without a position; with terrain data (terrainStatus
	 * OK), so the default TERRAIN frame is kept.
	 */
	private static DroneLiveState state(int droneId, LinkStatus linkStatus) {
		TelemetryMessageDto message = new TelemetryMessageDto(2, UUID.randomUUID(), droneId, 1L, T0,
				null, null, null, null, new TelemetryMessageDto.Status("GUIDED", true), null, null,
				new TelemetryMessageDto.Terrain(1000.0, 120.0, TelemetryMessageDto.TERRAIN_OK), null);
		return new DroneLiveState(message, T0, Duration.ZERO, linkStatus);
	}

	/** Drone 1, ONLINE and in the air, with the given terrainStatus. */
	private static DroneLiveState stateWithTerrain(String terrainStatus) {
		boolean ok = TelemetryMessageDto.TERRAIN_OK.equals(terrainStatus);
		TelemetryMessageDto message = new TelemetryMessageDto(2, UUID.randomUUID(), 1, 1L, T0,
				new TelemetryMessageDto.Position(38.6, 39.3, 990.0, 120.0, 90.0), null, null, null,
				new TelemetryMessageDto.Status("GUIDED", true), null, null,
				new TelemetryMessageDto.Terrain(ok ? 1000.0 : null, ok ? 120.0 : null, terrainStatus), null);
		return new DroneLiveState(message, T0, Duration.ZERO, LinkStatus.ONLINE);
	}

	private static final class StepClock extends Clock {

		private Instant now;

		StepClock(Instant now) {
			this.now = now;
		}

		void set(Instant now) {
			this.now = now;
		}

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


	@Test
	void missionUploadCarriesTheAltitudeFrameAndTheNavigationParameters() throws Exception {
		List<List<Double>> two = List.of(List.of(38.61, 39.28, 100.0), List.of(38.62, 39.29, 100.0));

		CommandDto command = service(false).issue(1, CommandType.MISSION_UPLOAD, Map.of("waypoints", two));

		assertThat(command.params()).containsEntry("altFrame", "TERRAIN").containsEntry("wpRadius", 40.0)
				.containsEntry("l1Period", 15.0);
		ArgumentCaptor<CommandMessageDto> message = ArgumentCaptor.forClass(CommandMessageDto.class);
		verify(publisher).publish(message.capture());
		assertThat(message.getValue().params()).containsEntry("altFrame", "TERRAIN");
	}

	@Test
	void gotoGetsTheAltitudeFrameButNoNavigationParameters() throws Exception {
		CommandDto command = service(false).issue(1, CommandType.GOTO, Map.of("lat", 38.6063, "lon", 39.2914, "alt", 120));

		assertThat(command.params()).containsEntry("altFrame", "TERRAIN").doesNotContainKeys("wpRadius", "l1Period");
	}

	@Test
	void commandsWithoutAltitudesGetNoAltitudeFrame() throws Exception {
		CommandDto command = service(false).issue(1, CommandType.RTL, Map.of());

		assertThat(command.params()).doesNotContainKeys("altFrame", "wpRadius", "l1Period");
		assertThat(command.note()).isNull();
	}

	// --- landing sequence of ROUTE / MISSION_UPLOAD ----------------------------------

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = {"ROUTE", "MISSION_UPLOAD"})
	void uploadsCarryTheLandingSequenceAtTheHome(CommandType type) throws Exception {
		CommandDto command = issueWithAltitudes(service(false), type);

		assertThat(command.params()).containsEntry("landing", QUEUE_PARAMS);
		assertThat(command.note()).isNull();
		assertThat(publishedParams()).containsEntry("landing", QUEUE_PARAMS);
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = {"GOTO", "LAND", "RTL", "LOITER"})
	void otherCommandsCarryNoLandingSequence(CommandType type) throws Exception {
		CommandDto command = type == CommandType.RTL || type == CommandType.LOITER
				? service(false).issue(1, type, null) : issueWithAltitudes(service(false), type);

		assertThat(command.params()).doesNotContainKey("landing");
	}

	@Test
	void aGotoSentAsARouteAndAResumeSentAsAnUploadCarryItToo() throws Exception {
		when(routeService.plan(any(), anyDouble(), anyDouble())).thenReturn(new RoutePlan(false,
				List.of(List.of(38.605, 39.30), List.of(38.61, 39.29)), 2500, List.of("Kışla")));
		when(droneMissionService.resumeUpload(1)).thenReturn(Optional.of(Map.of(
				"waypoints", List.of(List.of(38.61, 39.28, 100), List.of(38.62, 39.29, 100)), "loop", true,
				"startSeq", 2)));
		CommandService service = service(false);

		CommandDto route = service.issue(1, CommandType.GOTO, Map.of("lat", 38.61, "lon", 39.29, "alt", 120));
		CommandDto upload = service.issue(1, CommandType.RESUME_MISSION, null);

		assertThat(route.type()).isEqualTo(CommandType.ROUTE);
		assertThat(route.params()).containsEntry("landing", QUEUE_PARAMS);
		assertThat(upload.type()).isEqualTo(CommandType.MISSION_UPLOAD);
		assertThat(upload.params()).containsEntry("landing", QUEUE_PARAMS).containsEntry("startSeq", 2);
	}

	@Test
	void withoutAHomeTheUploadGoesWithoutTheLandingSequenceAndANote() throws Exception {
		when(landingService.planQueue(any())).thenReturn(Optional.empty());

		CommandDto command = issueWithAltitudes(service(false), CommandType.MISSION_UPLOAD);

		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);
		assertThat(command.params()).doesNotContainKey("landing");
		assertThat(command.note()).isEqualTo("İniş dizisi eklenemedi, batarya bitince İHA evin üstünde tur atabilir: "
				+ "İHA'nın home noktası bilinmiyor");
	}

	@Test
	void aBlockedLandingLegLeavesTheLandingSequenceOutAfterTheTerrainNote() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(stateWithTerrain("UNAVAILABLE")));
		when(landingService.planQueue(any())).thenThrow(new LandingBlockedException(
				LandingBlockedException.Reason.LANDING_BLOCKED, List.of("Orduevi")));

		CommandDto command = issueWithAltitudes(service(false), CommandType.ROUTE);

		assertThat(publishedParams()).doesNotContainKey("landing");
		assertThat(command.note()).isEqualTo(CommandService.TERRAIN_FALLBACK_NOTE + ". "
				+ CommandService.LANDING_QUEUE_MISSING_NOTE + "İniş bacağı yasak bölgeden geçiyor: Orduevi");
	}

	// --- altitude frame: TERRAIN only with terrain data ----------------------------

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = {"GOTO", "ROUTE", "MISSION_UPLOAD", "LAND"})
	void terrainStatusOkKeepsTheTerrainFrameWithoutANote(CommandType type) throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(stateWithTerrain("OK")));

		CommandDto command = issueWithAltitudes(service(false), type);

		assertThat(command.params()).containsEntry("altFrame", "TERRAIN");
		assertThat(command.note()).isNull();
		assertThat(publishedParams()).containsEntry("altFrame", "TERRAIN");
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = {"GOTO", "ROUTE", "MISSION_UPLOAD", "LAND"})
	void terrainPendingFallsBackToRelativeWithANote(CommandType type) throws Exception {
		assertFallsBackToRelative(type, stateWithTerrain("PENDING"));
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = {"GOTO", "ROUTE", "MISSION_UPLOAD", "LAND"})
	void terrainUnavailableFallsBackToRelativeWithANote(CommandType type) throws Exception {
		assertFallsBackToRelative(type, stateWithTerrain("UNAVAILABLE"));
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = {"GOTO", "ROUTE", "MISSION_UPLOAD", "LAND"})
	void noTerrainReportFallsBackToRelativeWithANote(CommandType type) throws Exception {
		// An adapter older than the terrain object sends none at all.
		assertFallsBackToRelative(type, state(1, true, 120.0));
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = {"GOTO", "ROUTE", "MISSION_UPLOAD", "LAND"})
	void nullTerrainStatusFallsBackToRelativeWithANote(CommandType type) throws Exception {
		assertFallsBackToRelative(type, stateWithTerrain(null));
	}

	@Test
	void gotoSentAsARouteAlsoFallsBack() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(stateWithTerrain("PENDING")));
		when(routeService.plan(any(), anyDouble(), anyDouble())).thenReturn(new RoutePlan(false,
				List.of(List.of(38.605, 39.30), List.of(38.61, 39.29)), 2500, List.of("Kışla")));

		CommandDto command = service(false).issue(1, CommandType.GOTO, Map.of("lat", 38.61, "lon", 39.29, "alt", 120));

		assertThat(command.type()).isEqualTo(CommandType.ROUTE);
		assertThat(command.params()).containsEntry("altFrame", "RELATIVE").containsEntry("wpRadius", 40.0);
		assertThat(command.note()).isEqualTo(CommandService.TERRAIN_FALLBACK_NOTE);
	}

	@ParameterizedTest
	@EnumSource(value = CommandType.class, names = {"GOTO", "ROUTE", "MISSION_UPLOAD"})
	void aTerrainFrameInTheRequestIsNotSentWithoutTerrainData(CommandType type) throws Exception {
		// Without terrain data the autopilot refuses to arm with terrain-frame items ("PreArm: terrain
		// disabled"), so no request may get one through.
		when(liveStateService.find(1)).thenReturn(Optional.of(stateWithTerrain("UNAVAILABLE")));
		List<List<Double>> two = List.of(List.of(38.61, 39.28, 100.0), List.of(38.62, 39.29, 100.0));
		Map<String, Object> params = type == CommandType.GOTO
				? Map.of("lat", 38.6063, "lon", 39.2914, "alt", 120, "altFrame", "TERRAIN")
				: Map.of("waypoints", two, "altFrame", "TERRAIN");

		CommandDto command = service(false).issue(1, type, params);

		assertThat(command.params()).containsEntry("altFrame", "RELATIVE");
		assertThat(publishedParams()).containsEntry("altFrame", "RELATIVE");
	}

	@Test
	void resumeMissionReloadAlsoFallsBackWithoutTerrainData() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(stateWithTerrain("UNAVAILABLE")));
		when(droneMissionService.resumeUpload(1)).thenReturn(Optional.of(Map.of(
				"waypoints", List.of(List.of(38.61, 39.28, 100), List.of(38.62, 39.29, 100)), "loop", false,
				"startSeq", 2)));

		CommandDto command = service(false).issue(1, CommandType.RESUME_MISSION, null);

		assertThat(command.type()).isEqualTo(CommandType.MISSION_UPLOAD);
		assertThat(command.note()).isEqualTo(CommandService.TERRAIN_FALLBACK_NOTE);
		assertThat(publishedParams()).containsEntry("altFrame", "RELATIVE");
	}

	@Test
	void relativeSettingNeedsNoTerrainAndGetsNoNote() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(stateWithTerrain("UNAVAILABLE")));
		MissionProperties relative = new MissionProperties(MissionProperties.AltitudeFrame.RELATIVE, 40, 15, 120, 120);

		CommandDto command = issueWithAltitudes(service(false, relative), CommandType.GOTO);

		assertThat(command.params()).containsEntry("altFrame", "RELATIVE");
		assertThat(command.note()).isNull();
	}

	@Test
	void theNoteStaysWithTheCommandResult() throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(stateWithTerrain("UNAVAILABLE")));
		CommandService service = service(false);
		CommandDto command = issueWithAltitudes(service, CommandType.GOTO);

		service.applyResult(result(command.id(), "ACCEPTED", "repositioning", T0.plusSeconds(1)));

		CommandDto done = service.find(command.id());
		assertThat(done.status()).isEqualTo(CommandStatus.ACCEPTED);
		assertThat(done.note()).isEqualTo("Arazi verisi yok, kalkışa göre irtifa kullanıldı");
		ArgumentCaptor<CommandDto> broadcast = ArgumentCaptor.forClass(CommandDto.class);
		verify(messagingTemplate, times(2)).convertAndSend(eq("/topic/commands"), broadcast.capture());
		assertThat(broadcast.getAllValues()).extracting(CommandDto::note)
				.containsOnly(CommandService.TERRAIN_FALLBACK_NOTE);
	}

	private void assertFallsBackToRelative(CommandType type, DroneLiveState state) throws Exception {
		when(liveStateService.find(1)).thenReturn(Optional.of(state));

		CommandDto command = issueWithAltitudes(service(false), type);

		assertThat(command.params()).containsEntry("altFrame", "RELATIVE");
		assertThat(command.note()).isEqualTo(CommandService.TERRAIN_FALLBACK_NOTE);
		assertThat(table.get(command.id()).getNote()).isEqualTo(CommandService.TERRAIN_FALLBACK_NOTE);
		assertThat(publishedParams()).containsEntry("altFrame", "RELATIVE");
	}

	/** A command of the type with valid params; LAND is planned by the (mocked) LandingService. */
	private CommandDto issueWithAltitudes(CommandService service, CommandType type) {
		List<List<Double>> two = List.of(List.of(38.61, 39.28, 100.0), List.of(38.62, 39.29, 100.0));
		return switch (type) {
			case GOTO -> service.issue(1, type, Map.of("lat", 38.6063, "lon", 39.2914, "alt", 120));
			case ROUTE, MISSION_UPLOAD -> service.issue(1, type, Map.of("waypoints", two));
			case LAND -> {
				when(landingService.plan(any())).thenReturn(new LandingPlan(38.6125, 39.285,
						LandingPlan.HomeSource.AUTOPILOT, 38.6017, 39.285, 60, 0));
				yield service.issue(1, type, null);
			}
			default -> throw new IllegalArgumentException(type.name());
		};
	}

	private Map<String, Object> publishedParams() throws Exception {
		ArgumentCaptor<CommandMessageDto> message = ArgumentCaptor.forClass(CommandMessageDto.class);
		verify(publisher).publish(message.capture());
		return message.getValue().params();
	}

}
