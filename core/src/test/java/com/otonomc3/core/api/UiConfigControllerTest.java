package com.otonomc3.core.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.config.UiProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** GET /api/ui/config. The token here is a made-up one; the real one is only in .env. */
@ExtendWith(OutputCaptureExtension.class)
class UiConfigControllerTest {

	private static final String FAKE_TOKEN = "sahte-test-token";

	@Test
	void givesTheTokenUncachedAndNeverLogsIt(CapturedOutput output) throws Exception {
		mvc(new UiProperties(" " + FAKE_TOKEN + "\n", 3000, 30000)).perform(get("/api/ui/config"))
				.andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(jsonPath("$.cesiumIonToken").value(FAKE_TOKEN))
				.andExpect(jsonPath("$.terrainSource").value("ION"))
				.andExpect(jsonPath("$.modelMaxDistanceM").value(3000))
				.andExpect(jsonPath("$.iconMaxDistanceM").value(30000))
				.andExpect(jsonPath("$.conflict.warnHorizontalM").value(150))
				.andExpect(jsonPath("$.conflict.criticalVerticalM").value(15))
				.andExpect(jsonPath("$.conflict.loiterRadiusM").value(80));

		assertThat(output.getAll()).doesNotContain(FAKE_TOKEN);
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", "  " })
	void withoutATokenTheTerrainIsFlat(String token) throws Exception {
		mvc(new UiProperties(token, 3000, 30000)).perform(get("/api/ui/config"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.cesiumIonToken").isEmpty())
				.andExpect(jsonPath("$.terrainSource").value("FLAT"));
	}

	@Test
	void theTokenIsNotInTheTextOfTheRecords() {
		UiProperties properties = new UiProperties(FAKE_TOKEN, 3000, 30000);
		UiConfigDto dto = new UiConfigController(properties, ConflictProperties.defaults()).config().getBody();

		assertThat(properties.toString()).doesNotContain(FAKE_TOKEN).contains("(set)");
		assertThat(String.valueOf(dto)).doesNotContain(FAKE_TOKEN).contains("(set)");
	}

	@Test
	void theDistancesMustBeInOrder() {
		assertThatThrownBy(() -> new UiProperties(FAKE_TOKEN, 3000, 2000))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("model-max-distance-m")
				.hasMessageNotContaining(FAKE_TOKEN);
	}

	private static MockMvc mvc(UiProperties properties) {
		return MockMvcBuilders.standaloneSetup(new UiConfigController(properties, ConflictProperties.defaults())).build();
	}

}
