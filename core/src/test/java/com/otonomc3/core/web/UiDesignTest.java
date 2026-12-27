package com.otonomc3.core.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The rules of docs/DESIGN.md that can be read from the page's sources. */
class UiDesignTest {

	/** A color written out instead of a token. */
	private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{3,8}\\b");
	/** A line that defines a token, e.g. "--bg-0: #150f23;". */
	private static final Pattern TOKEN_LINE = Pattern.compile("(?m)^\\s*--[\\w-]+:.*$");
	private static final Pattern COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");

	@ParameterizedTest
	@ValueSource(strings = { "map.css", "test.css", "report.css", "login.css" })
	void colorsAreTokensAndUpperCaseIsNotLeftToCss(String sheet) throws IOException {
		String css = COMMENT.matcher(read("/static/css/" + sheet)).replaceAll("");

		assertThat(HEX_COLOR.matcher(TOKEN_LINE.matcher(css).replaceAll("")).find()).as("hex color in %s", sheet).isFalse();
		// The Turkish i needs toLocaleUpperCase('tr-TR') (OtonomUi.upper).
		assertThat(css).doesNotContain("text-transform", "gradient(to ", "linear-gradient");
	}

	@Test
	void theLimeMarksOnlyTheActiveOperation() throws IOException {
		String css = read("/static/css/map.css");

		assertThat(css.split(Pattern.quote("var(--brand-lime)"), -1)).hasSize(2);
		assertThat(css.substring(0, css.indexOf("var(--brand-lime)"))).contains(".topbar-operation .operation-title {");
		assertThat(read("/static/css/test.css")).doesNotContain("--brand-lime");
	}

	@ParameterizedTest
	@ValueSource(strings = { "index.html", "test.html", "report.html", "login.html" })
	void pagesLoadTheFontsOfTheGuide(String page) throws IOException {
		assertThat(read("/static/" + page)).contains("family=Rubik:wght@400;500;600;700", "family=JetBrains+Mono");
	}

	@Test
	void theDrawersHaveTheKeysOfTheGuide() throws IOException {
		assertThat(read("/static/js/layout.js")).contains(
				"{ f: 'fleet', g: 'missions', b: 'zones', o: 'operations', a: 'alarms' }");
	}

	private static String read(String path) throws IOException {
		try (InputStream in = UiDesignTest.class.getResourceAsStream(path)) {
			assertThat(in).as(path).isNotNull();
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

}
