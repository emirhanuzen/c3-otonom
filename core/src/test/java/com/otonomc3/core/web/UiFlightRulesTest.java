package com.otonomc3.core.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The page works out no flight phase of its own: "on the ground", "in the air" and which command
 * is allowed come from the core's live state (flightPhase, availableCommands, statusText,
 * primaryCommand). No script compares the altitude, the speed or the armed state to decide them.
 */
class UiFlightRulesTest {

	/** altRel/agl/groundSpeed compared with a number, e.g. "altRel < 10" or "groundSpeed >= 3". */
	private static final Pattern HEIGHT_OR_SPEED_RULE = Pattern.compile(
			"(altRel|agl|groundSpeed|airSpeed)\s*(<|>|<=|>=)\s*[0-9A-Z_]");
	/** A command decided from the armed state, e.g. "status?.armed === false". */
	private static final Pattern ARMED_RULE = Pattern.compile("armed\s*[!=]==\s*(true|false)");

	@ParameterizedTest
	@ValueSource(strings = { "map.js", "missions.js", "mission-logic.js", "operations.js", "operation-logic.js",
			"commands.js", "test.js", "replay-logic.js", "replay.js" })
	void scriptsHaveNoFlightRulesOfTheirOwn(String script) throws IOException {
		String source = read("/static/js/" + script);

		assertThat(HEIGHT_OR_SPEED_RULE.matcher(source).find()).as("%s compares a height or speed", script).isFalse();
		assertThat(ARMED_RULE.matcher(source).find()).as("%s decides from the armed state", script).isFalse();
		assertThat(source).doesNotContain("MIN_AIRBORNE_ALT_REL", "isOnGround(", "isAirborne(");
	}

	/** A listener passes its event, which confirmPendingCommand would take for "raised": GİT would send +30 m. */
	@Test
	void sendingAGotoAsShownIsNotTakenForTheRaisedOne() throws IOException {
		assertThat(read("/static/js/map.js")).doesNotContainPattern("addEventListener\\([^)]*, confirmPendingCommand\\)");
	}

	/** The auto start switch itself holds the value that is sent, so it cannot show one thing and send another. */
	@Test
	void theAutoStartSwitchIsWhatIsSent() throws IOException {
		assertThat(read("/static/js/operations.js")).contains("autoEl.checked = state.checked;", "auto: autoEl.checked };",
				"autoStart: auto };");
	}

	private static String read(String path) throws IOException {
		try (InputStream in = UiFlightRulesTest.class.getResourceAsStream(path)) {
			assertThat(in).as(path).isNotNull();
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

}
