package capital.scalable.agent.engine.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.WatchItem;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The watch band speaks in both systems on the same moves.
 *
 * <p>The two thresholds differ on purpose — 5% up, 3% down in the shipped config, the lower one
 * tightened deliberately.
 *
 * <p>Baselines carried the watchlist as data and never exercised the band, so a port that
 * transposed the pair would have reproduced every frozen case exactly: only a move between three
 * and five percent tells them apart, and no case sat there.
 *
 * <p>Hence {@code down-four-percent} and {@code up-four-percent}: identical magnitude, opposite
 * outcomes. A symmetric test suite cannot distinguish a correct implementation from a swapped one.
 *
 * <p>Regenerate with {@code python3 tests/parity.py --freeze}.
 */
class WatchBandParityTest {

	private static final Path BASELINE =
			Path.of("tests", "baselines", "watch", "band.json").toAbsolutePath().normalize();

	private static final String ISIN = "NL0010273215";

	/** The shipped band: up and down are not the same number, and must not be made so. */
	private static final WatchBandService.Band BAND =
			new WatchBandService.Band(List.of(new BigDecimal("5.0")), List.of(new BigDecimal("3.0")), new BigDecimal("40"));

	@Test
	@DisplayName("every frozen watch decision is reproduced")
	void bandMatchesThePythonBaseline() throws IOException {
		assertThat(BASELINE)
				.as("frozen watch baseline is missing — run: python3 tests/parity.py --freeze")
				.isRegularFile();

		JsonNode cases = new ObjectMapper().readTree(Files.readString(BASELINE)).get("cases");
		assertThat(cases.size()).as("a baseline with no cases would pass vacuously").isPositive();

		cases.propertyNames().forEach(name -> {
			JsonNode expected = cases.get(name);
			WatchItem item = new WatchItem(ISIN, "probe", null,
					new BigDecimal(expected.get("price").asString()), "EUR", false);
			AlertState state = AlertState.of(Map.of(
					AlertKey.watchAnchor(ISIN), new BigDecimal(expected.get("anchor").asString())));

			WatchBandService.Outcome outcome =
					new WatchBandService(new RealertLadderService()).evaluate(List.of(item), state, isin -> BAND, false);

			assertThat(!outcome.moves().isEmpty())
					.as("%s: %s -> %s", name, expected.get("anchor").asString(),
							expected.get("price").asString())
					.isEqualTo(expected.get("alerted").asBoolean());
		});
	}

	@Test
	@DisplayName("the baseline separates the two thresholds")
	void baselineDistinguishesUpFromDown() throws IOException {
		// Guards the guard. If both four-percent cases were dropped, a transposed band would pass
		// and this file would still look like it covered the band.
		JsonNode cases = new ObjectMapper().readTree(Files.readString(BASELINE)).get("cases");

		assertThat(cases.get("down-four-percent").get("alerted").asBoolean())
				.as("a 4%% fall must alert on a 3%% down threshold").isTrue();
		assertThat(cases.get("up-four-percent").get("alerted").asBoolean())
				.as("a 4%% rise must stay quiet under a 5%% up threshold").isFalse();
	}
}
