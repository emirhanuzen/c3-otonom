package com.otonomc3.core.operation.api;

import static org.hamcrest.Matchers.containsString;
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
import java.util.Locale;

import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.service.InvalidOperationQueryException;
import com.otonomc3.core.operation.service.OperationAction;
import com.otonomc3.core.operation.service.OperationNotFoundException;
import com.otonomc3.core.operation.service.OperationService;
import com.otonomc3.core.operation.service.OperationStateException;
import com.otonomc3.core.operation.service.OperationStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(OperationController.class)
class OperationControllerTest {

	private static final Instant T0 = Instant.parse("2026-12-21T12:00:00Z");
	private static final OperationRequestDto REQUEST = new OperationRequestDto("Şafak", "Gözetleme");
	private static final String BODY = "{\"name\":\"Şafak\",\"objective\":\"Gözetleme\"}";

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private OperationService service;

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
	@EnumSource(OperationAction.class)
	void everyTransitionIs202(OperationAction action) throws Exception {
		when(service.transition(3, action)).thenReturn(operation(OperationStatus.ACTIVE));

		mvc.perform(post(path(action)))
				.andExpect(status().isAccepted())
				.andExpect(jsonPath("$.status").value("ACTIVE"));
		verify(service).transition(3, action);
	}

	@ParameterizedTest
	@EnumSource(OperationAction.class)
	void refusedTransitionIs409(OperationAction action) throws Exception {
		when(service.transition(3, action))
				.thenThrow(OperationStateException.transition(3, OperationStatus.COMPLETED, action));

		mvc.perform(post(path(action)))
				.andExpect(status().isConflict())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.title").value("Operation state conflict"))
				.andExpect(jsonPath("$.detail").value(containsString("durumu \"tamamlandı\"")))
				.andExpect(jsonPath("$.operationId").value(3))
				.andExpect(jsonPath("$.operationStatus").value("COMPLETED"));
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

	private static String path(OperationAction action) {
		return "/api/operations/3/" + action.name().toLowerCase(Locale.ROOT);
	}

	private static OperationDto operation(OperationStatus status) {
		return new OperationDto(3L, "Şafak", "Gözetleme", status, null, null, T0, T0);
	}

}
