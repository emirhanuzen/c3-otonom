package com.otonomc3.core.operation.api;

import com.otonomc3.core.conflict.dto.CommandConflictDto;
import com.otonomc3.core.conflict.service.CommandConflictChecker;
import com.otonomc3.core.operation.service.OperationConflictService;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;

import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.operation.dto.OperationChangeDto;
import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationDroneResultDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationEventDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.service.DroneAlreadyInOperationException;
import com.otonomc3.core.operation.service.DroneBusyException;
import com.otonomc3.core.operation.service.InvalidOperationQueryException;
import com.otonomc3.core.operation.service.OperationAction;
import com.otonomc3.core.operation.service.OperationCommandService;
import com.otonomc3.core.operation.service.OperationDroneNotFoundException;
import com.otonomc3.core.operation.service.OperationEventService;
import com.otonomc3.core.operation.service.OperationEventSeverity;
import com.otonomc3.core.operation.service.OperationEventType;
import com.otonomc3.core.operation.service.OperationNotFoundException;
import com.otonomc3.core.operation.service.OperationService;
import com.otonomc3.core.operation.service.OperationStateException;
import com.otonomc3.core.operation.service.OperationStatus;
import com.otonomc3.core.testsupport.LoggedInUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.OngoingStubbing;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(OperationController.class)
@Import(LoggedInUser.class)
class OperationControllerTest {

	private static final Instant T0 = Instant.parse("2026-12-21T12:00:00Z");
	private static final OperationRequestDto REQUEST = new OperationRequestDto("Şafak", "Gözetleme");
	private static final String BODY = "{\"name\":\"Şafak\",\"objective\":\"Gözetleme\"}";

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private OperationService service;

	@MockitoBean
	private CommandConflictChecker conflictChecker;

	@MockitoBean
	private OperationConflictService conflictService;

	@MockitoBean
	private OperationCommandService commandService;

	@MockitoBean
	private OperationEventService eventService;

	@Test
	void eventsAreListedAsTheServiceOrdersThem() throws Exception {
		when(eventService.find(3, 2)).thenReturn(List.of(
				new OperationEventDto(9L, 3L, T0, OperationEventType.COMMAND_RESULT, OperationEventSeverity.ERROR, 2,
						"IHA-2", "ref", "IHA-2: Eve dön reddedildi", null),
				new OperationEventDto(8L, 3L, T0, OperationEventType.STATUS_CHANGED, OperationEventSeverity.INFO, null,
						null, null, "Operasyon başlatıldı", "ayse")));

		mvc.perform(get("/api/operations/3/events").param("limit", "2"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2))
				.andExpect(jsonPath("$[0].id").value(9))
				.andExpect(jsonPath("$[0].operationId").value(3))
				.andExpect(jsonPath("$[0].at").value("2026-12-21T12:00:00Z"))
				.andExpect(jsonPath("$[0].type").value("COMMAND_RESULT"))
				.andExpect(jsonPath("$[0].severity").value("ERROR"))
				.andExpect(jsonPath("$[0].droneId").value(2))
				.andExpect(jsonPath("$[0].droneLabel").value("IHA-2"))
				.andExpect(jsonPath("$[0].refId").value("ref"))
				.andExpect(jsonPath("$[0].summary").value("IHA-2: Eve dön reddedildi"))
				.andExpect(jsonPath("$[0].actor").value(nullValue()))
				.andExpect(jsonPath("$[1].id").value(8))
				.andExpect(jsonPath("$[1].actor").value("ayse"))
				.andExpect(jsonPath("$[1].severity").value("INFO"))
				.andExpect(jsonPath("$[1].droneLabel").value(nullValue()));
	}

	@Test
	void eventsWithoutALimitLeaveItToTheService() throws Exception {
		mvc.perform(get("/api/operations/3/events")).andExpect(status().isOk());
		verify(eventService).find(3, null);
	}

	@Test
	void eventsWithABadLimitAre400AndOfAnUnknownOperation404() throws Exception {
		when(eventService.find(3, 1001)).thenThrow(new InvalidOperationQueryException("limit 1 ile 1000 arasında olmalı"));
		when(eventService.find(99, null)).thenThrow(new OperationNotFoundException(99));

		mvc.perform(get("/api/operations/3/events").param("limit", "1001"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value("limit 1 ile 1000 arasında olmalı"));
		mvc.perform(get("/api/operations/99/events")).andExpect(status().isNotFound());
	}

	@Test
	void listsTheOperationsOfAStatus() throws Exception {
		when(service.findAll("ACTIVE")).thenReturn(List.of(operation(OperationStatus.ACTIVE)));

		mvc.perform(get("/api/operations").param("status", "ACTIVE"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].id").value(3))
				.andExpect(jsonPath("$[0].status").value("ACTIVE"));
	}

	@Test
	void unknownStatusFilterIs400() throws Exception {
		when(service.findAll("X")).thenThrow(new InvalidOperationQueryException("Geçersiz durum: X"));

		mvc.perform(get("/api/operations").param("status", "X"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value("Geçersiz durum: X"));
	}

	@Test
	void createIs201WithLocation() throws Exception {
		when(service.create(REQUEST)).thenReturn(operation(OperationStatus.PLANNED));

		mvc.perform(post("/api/operations").contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isCreated())
				.andExpect(header().string("Location", "/api/operations/3"))
				.andExpect(jsonPath("$.name").value("Şafak"))
				.andExpect(jsonPath("$.status").value("PLANNED"));
	}

	@Test
	void blankNameIs400InTurkish() throws Exception {
		mvc.perform(post("/api/operations").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"  \"}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.title").value("Invalid operation"))
				.andExpect(jsonPath("$.detail").value("Operasyon adı boş olamaz"));
		verifyNoInteractions(service);
	}

	@Test
	void tooLongFieldsAre400() throws Exception {
		String body = "{\"name\":\"" + "a".repeat(101) + "\",\"objective\":\"" + "b".repeat(501) + "\"}";

		mvc.perform(put("/api/operations/3").contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value(containsString("Operasyon adı en fazla 100 karakter olabilir")))
				.andExpect(jsonPath("$.detail").value(containsString("Operasyon amacı en fazla 500 karakter olabilir")));
		verifyNoInteractions(service);
	}

	@Test
	void findUpdateAndDelete() throws Exception {
		when(service.find(3)).thenReturn(operation(OperationStatus.PLANNED));
		when(service.update(3, REQUEST)).thenReturn(operation(OperationStatus.PLANNED));

		mvc.perform(get("/api/operations/3")).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(3));
		mvc.perform(put("/api/operations/3").contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isOk());
		mvc.perform(delete("/api/operations/3")).andExpect(status().isNoContent());
		verify(service).delete(3);
	}

	@Test
	void unknownOperationIs404() throws Exception {
		when(service.find(9)).thenThrow(new OperationNotFoundException(9));

		mvc.perform(get("/api/operations/9"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.title").value("Operation not found"))
				.andExpect(jsonPath("$.detail").value("9 numaralı operasyon yok"))
				.andExpect(jsonPath("$.operationId").value(9));
	}

	@ParameterizedTest
	@ValueSource(strings = { "start", "pause", "resume", "complete", "abort" })
	void everyTransitionIs202WithTheDronesResults(String action) throws Exception {
		UUID commandId = UUID.randomUUID();
		stub(action).thenReturn(new OperationChangeDto(operation(OperationStatus.ACTIVE),
				List.of(OperationDroneResultDto.sent(1, CommandType.LOITER, commandId),
						OperationDroneResultDto.skipped(2, "İHA yerde"))));

		mvc.perform(post("/api/operations/3/" + action))
				.andExpect(status().isAccepted())
				.andExpect(jsonPath("$.operation.status").value("ACTIVE"))
				.andExpect(jsonPath("$.operation.drones[0].missionId").value(5))
				.andExpect(jsonPath("$.results[0].outcome").value("SENT"))
				.andExpect(jsonPath("$.results[0].command").value("LOITER"))
				.andExpect(jsonPath("$.results[0].commandId").value(commandId.toString()))
				.andExpect(jsonPath("$.results[1].outcome").value("SKIPPED"))
				.andExpect(jsonPath("$.results[1].reason").value("İHA yerde"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "start", "pause", "resume", "complete", "abort" })
	void refusedTransitionIs409(String action) throws Exception {
		stub(action).thenThrow(OperationStateException.transition(3, OperationStatus.COMPLETED,
				OperationAction.valueOf(action.toUpperCase(Locale.ROOT))));

		mvc.perform(post("/api/operations/3/" + action))
				.andExpect(status().isConflict())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.title").value("Operation state conflict"))
				.andExpect(jsonPath("$.detail").value(containsString("durumu \"tamamlandı\"")))
				.andExpect(jsonPath("$.operationId").value(3))
				.andExpect(jsonPath("$.operationStatus").value("COMPLETED"));
	}

	@Test
	void completeReturnsHomeOnlyWhenAsked() throws Exception {
		mvc.perform(post("/api/operations/3/complete").contentType(MediaType.APPLICATION_JSON)
				.content("{\"returnHome\":true}")).andExpect(status().isAccepted());
		verify(commandService).complete(3, true);

		mvc.perform(post("/api/operations/3/complete").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isAccepted());
		verify(commandService).complete(3, false);
	}

	@Test
	void startWithABusyDroneIs409() throws Exception {
		when(commandService.start(3)).thenThrow(new DroneBusyException(3, List.of(1), List.of("IHA-1 (\"Alaca\")")));

		mvc.perform(post("/api/operations/3/start"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.title").value("Drone in another operation"))
				.andExpect(jsonPath("$.detail").value(containsString("IHA-1 (\"Alaca\")")))
				.andExpect(jsonPath("$.droneIds[0]").value(1));
	}

	@Test
	void conflictsBeforeTheStart() throws Exception {
		when(conflictService.conflicts(3)).thenReturn(List.of(new CommandConflictDto(1, 2, CommandConflictDto.TARGET,
				90, 0, 30, true, "IHA-2'nin hedefine 90 m, aynı irtifa")));

		mvc.perform(get("/api/operations/3/conflicts"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].droneId").value(1))
				.andExpect(jsonPath("$[0].message").value("IHA-2'nin hedefine 90 m, aynı irtifa"));
	}

	@Test
	void startWithAltitudeOffsetsRaisesThoseDrones() throws Exception {
		when(commandService.start(3, Map.of(1, 30.0))).thenReturn(new OperationChangeDto(
				operation(OperationStatus.ACTIVE), List.of()));

		mvc.perform(post("/api/operations/3/start").contentType(MediaType.APPLICATION_JSON)
						.content("{\"altOffsetsM\":{\"1\":30}}"))
				.andExpect(status().isAccepted())
				.andExpect(jsonPath("$.operation.status").value("ACTIVE"));
	}

	@Test
	void addDroneIs201() throws Exception {
		when(commandService.addDrone(3, new OperationDroneRequestDto(1, 5L))).thenReturn(new OperationChangeDto(
				operation(OperationStatus.PLANNED), List.of(OperationDroneResultDto.skipped(1, "Operasyon henüz başlamadı"))));

		mvc.perform(post("/api/operations/3/drones").contentType(MediaType.APPLICATION_JSON)
				.content("{\"droneId\":1,\"missionId\":5}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.operation.drones[0].droneId").value(1))
				.andExpect(jsonPath("$.results[0].outcome").value("SKIPPED"));
	}

	@Test
	void addDroneWithoutAnIdIs400InTurkish() throws Exception {
		mvc.perform(post("/api/operations/3/drones").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value("İHA kimliği (droneId) verilmeli"));
		verifyNoInteractions(commandService);
	}

	@Test
	void addDroneRefusals() throws Exception {
		OperationDroneRequestDto request = new OperationDroneRequestDto(1, null);
		when(commandService.addDrone(3, request)).thenThrow(new DroneAlreadyInOperationException(3, 1));
		when(commandService.addDrone(4, request))
				.thenThrow(OperationStateException.drones(4, OperationStatus.ABORTED));

		mvc.perform(post("/api/operations/3/drones").contentType(MediaType.APPLICATION_JSON).content("{\"droneId\":1}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value("IHA-1 zaten bu operasyonda"));
		mvc.perform(post("/api/operations/4/drones").contentType(MediaType.APPLICATION_JSON).content("{\"droneId\":1}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.operationStatus").value("ABORTED"));
	}

	@Test
	void removeDroneIs204Or404() throws Exception {
		doThrow(new OperationDroneNotFoundException(3, 2)).when(commandService).removeDrone(3, 2);

		mvc.perform(delete("/api/operations/3/drones/1")).andExpect(status().isNoContent());
		verify(commandService).removeDrone(3, 1);
		mvc.perform(delete("/api/operations/3/drones/2"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.detail").value("IHA-2 bu operasyonda değil"));
	}

	@Test
	void editingOrDeletingAStartedOperationIs409() throws Exception {
		when(service.update(3, REQUEST)).thenThrow(OperationStateException.edit(3, OperationStatus.ACTIVE));
		doThrow(OperationStateException.delete(3, OperationStatus.ACTIVE)).when(service).delete(3);

		mvc.perform(put("/api/operations/3").contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value("Operasyon düzenlenemez: durumu \"aktif\""));
		mvc.perform(delete("/api/operations/3"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value("Operasyon silinemez: durumu \"aktif\""));
	}

	private OngoingStubbing<OperationChangeDto> stub(String action) {
		return when(switch (action) {
			case "start" -> commandService.start(3);
			case "pause" -> commandService.pause(3);
			case "resume" -> commandService.resume(3);
			case "complete" -> commandService.complete(3, false);
			default -> commandService.abort(3);
		});
	}

	private static OperationDto operation(OperationStatus status) {
		return new OperationDto(3L, "Şafak", "Gözetleme", status, null, null, T0, T0,
				List.of(new OperationDroneDto(1, 5L, T0)), null, null);
	}

}
