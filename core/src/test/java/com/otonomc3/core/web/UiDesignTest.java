package com.otonomc3.core.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The rules of docs/DESIGN.md that can be read from the page's sources. */
class UiDesignTest {

	/** A color written out instead of a token. */
	private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{3,8}\\b");
	/** A line that defines a token, e.g. "--bg-0: #111418;". */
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

	/** DESIGN.md 2: 4.5:1 for the main, secondary and status text; the dark --crit-text is never put on --bg-2. */
	@ParameterizedTest
	@ValueSource(strings = { "dark", "light" })
	void textIsReadableOnTheBackgrounds(String theme) throws IOException {
		String css = read("/static/css/map.css");
		String block = css.substring(css.indexOf(":root[data-theme=\"" + theme + "\"] {"));
		block = block.substring(0, block.indexOf('}'));
		boolean light = theme.equals("light");
		double[] text = color(block, "--text-1");
		double[] warn = color(css, "--warn");
		double[] crit = color(css, "--crit");
		if (light) {
			assertThat(block).contains("--warn-text: color-mix(in srgb, var(--warn) 55%, var(--text-1));",
					"--crit-text: color-mix(in srgb, var(--crit) 70%, var(--text-1));");
			warn = mix(warn, text, 0.55);
			crit = mix(crit, text, 0.70);
		}
		for (String background : new String[] { "--bg-0", "--bg-1", "--bg-2" }) {
			double[] ground = color(block, background);
			assertThat(contrast(text, ground)).as("--text-1 on %s", background).isGreaterThanOrEqualTo(4.5);
			assertThat(contrast(color(block, "--text-2"), ground)).as("--text-2 on %s", background).isGreaterThanOrEqualTo(4.5);
			assertThat(contrast(warn, ground)).as("--warn-text on %s", background).isGreaterThanOrEqualTo(4.5);
			assertThat(contrast(color(block, light ? "--accent-strong" : "--accent"), ground))
					.as("--accent-text on %s", background).isGreaterThanOrEqualTo(4.5);
			if (light || !background.equals("--bg-2")) {
				assertThat(contrast(crit, ground)).as("--crit-text on %s", background).isGreaterThanOrEqualTo(4.5);
			}
		}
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

	/** DESIGN.md 6: both choices are in the drawer, and the 2D tiles keep their own filter. */
	@Test
	void theTerrainColorOf3dCanBeChosen() throws IOException {
		String page = read("/static/index.html");
		String layers = page.substring(page.indexOf("data-pane=\"layers\""));

		assertThat(layers).containsSubsequence("Arazi rengi", "data-terrain-color=\"natural\"", ">DOĞAL</button>",
				"data-terrain-color=\"muted\"", ">SÖNÜK</button>");
		assertThat(read("/static/css/map.css")).contains(
				"--tile-filter: invert(1) grayscale(1) brightness(0.62) contrast(0.72) sepia(0.3) hue-rotate(180deg);",
				"--tile-filter: grayscale(0.8) contrast(0.85) brightness(1.02);");
	}

	private static double[] color(String css, String token) {
		Matcher value = Pattern.compile("(?m)^\\s*" + token + ": #([0-9a-f]{6});").matcher(css);
		assertThat(value.find()).as(token).isTrue();
		int rgb = Integer.parseInt(value.group(1), 16);
		return new double[] { rgb >> 16, rgb >> 8 & 0xff, rgb & 0xff };
	}

	private static double[] mix(double[] a, double[] b, double share) {
		double[] mixed = new double[3];
		Arrays.setAll(mixed, i -> a[i] * share + b[i] * (1 - share));
		return mixed;
	}

	/** The WCAG contrast ratio. */
	private static double contrast(double[] a, double[] b) {
		double first = luminance(a);
		double second = luminance(b);
		return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
	}

	private static double luminance(double[] rgb) {
		double[] linear = Arrays.stream(rgb).map(v -> v / 255)
				.map(v -> v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4)).toArray();
		return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2];
	}

	private static String read(String path) throws IOException {
		try (InputStream in = UiDesignTest.class.getResourceAsStream(path)) {
			assertThat(in).as(path).isNotNull();
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

}
