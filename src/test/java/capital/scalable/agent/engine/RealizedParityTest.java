package capital.scalable.agent.engine;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.engine.service.RealizedLedgerService.Report;
import capital.scalable.agent.engine.service.RealizedLedgerService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Java FIFO ledger against the Python one, over frozen trade histories.
 *
 * <p>Each baseline carries the trades it was computed from, so both implementations consume
 * identical input and neither needs to agree with the other about how transactions are fetched,
 * filtered or ordered — which is a separate concern with its own failure modes.
 */
class RealizedParityTest {

	private static final Path BASELINES =
			Path.of("tests", "baselines", "realized").toAbsolutePath().normalize();

	private static final BigDecimal TOLERANCE = new BigDecimal("1e-9");

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final RealizedLedgerService ledger = new RealizedLedgerService();

	static Stream<Path> baselines() throws IOException {
		assertThat(BASELINES).as("frozen realized baselines are missing").isDirectory();
		try (Stream<Path> files = Files.list(BASELINES)) {
			List<Path> found = files.filter(p -> p.toString().endsWith(".json")).sorted().toList();
			assertThat(found).as("no realized baselines in %s", BASELINES).isNotEmpty();
			return found.stream();
		}
	}

	private static BigDecimal decimal(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return (Objects.isNull(value) || value.isNull()) ? null : new BigDecimal(value.asString());
	}

	private static void assertClose(BigDecimal expected, BigDecimal actual, String what) {
		if (Objects.isNull(expected) || Objects.isNull(actual)) {
			assertThat(actual).as(what).isEqualTo(expected);
			return;
		}
		BigDecimal scale = expected.abs().max(actual.abs()).max(BigDecimal.ONE);
		assertThat(expected.subtract(actual).abs())
				.as("%s: expected %s, got %s", what, expected, actual)
				.isLessThanOrEqualTo(TOLERANCE.multiply(scale));
	}

	private static List<Trade> tradesFrom(JsonNode document) {
		List<Trade> trades = new ArrayList<>();
		for (JsonNode node : document.get("trades")) {
			trades.add(new Trade(
					LocalDate.parse(node.get("when").asString()),
					node.get("isin").asString(),
					node.get("name").asString(),
					"sell".equalsIgnoreCase(node.get("kind").asString())
							? Trade.Kind.SELL : Trade.Kind.BUY,
					decimal(node, "quantity"),
					decimal(node, "amount")));
		}
		return trades;
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("baselines")
	@DisplayName("the Java ledger reproduces the Python realized figures")
	void reproducesPythonLedger(Path baseline) throws IOException {
		JsonNode document = MAPPER.readTree(Files.readString(baseline));
		String scenario = baseline.getFileName().toString();

		// Map.of(): the parity baselines predate withholding and assert the pairing alone.
		Report report = this.ledger.compute(tradesFrom(document),
				document.get("currency").asString(), Map.of());

		JsonNode expectedSales = document.get("sales");
		assertThat(report.sales()).as("%s: number of realized sales", scenario)
				.hasSize(expectedSales.size());

		for (int i = 0; i < expectedSales.size(); i++) {
			JsonNode expected = expectedSales.get(i);
			RealizedLedgerService.Sale actual = report.sales().get(i);
			String where = scenario + " / sale " + i + " (" + expected.get("isin").asString() + ")";

			assertThat(actual.isin()).as("%s: isin", where).isEqualTo(expected.get("isin").asString());
			assertThat(actual.when()).as("%s: date", where)
					.isEqualTo(LocalDate.parse(expected.get("when").asString()));
			assertClose(decimal(expected, "quantity"), actual.quantity(), where + ": quantity");
			assertClose(decimal(expected, "proceeds"), actual.proceeds(), where + ": proceeds");
			assertClose(decimal(expected, "cost"), actual.cost(), where + ": cost");
			assertClose(decimal(expected, "gain"), actual.gain(), where + ": gain");
			assertClose(decimal(expected, "gain_pct"), actual.gainPercent(), where + ": gain_pct");
		}

		JsonNode expectedUnmatched = document.get("unmatched");
		assertThat(report.unmatched()).as("%s: unmatched sales", scenario)
				.hasSize(expectedUnmatched.size());
		for (int i = 0; i < expectedUnmatched.size(); i++) {
			// The Python model records no ISIN for an unmatched sale, only a name, so identity
			// is compared on what both sides actually carry.
			assertThat(report.unmatched().get(i).name())
					.as("%s: unmatched %d name", scenario, i)
					.isEqualTo(expectedUnmatched.get(i).get("name").asString());
			assertClose(decimal(expectedUnmatched.get(i), "quantity"),
					report.unmatched().get(i).quantity(), scenario + ": unmatched quantity");
		}

		assertClose(decimal(document, "total"), report.total(), scenario + ": total");
	}

	@Test
	@DisplayName("the baselines exercise both a matched sale and an unmatched one")
	void baselinesCoverBothOutcomes() throws IOException {
		int sales = 0;
		int unmatched = 0;
		for (Path baseline : baselines().toList()) {
			JsonNode document = MAPPER.readTree(Files.readString(baseline));
			sales += document.get("sales").size();
			unmatched += document.get("unmatched").size();
		}
		// Without an unmatched case the riskiest path — inventing a cost basis — goes untested.
		assertThat(sales).as("no realized sale in any baseline").isPositive();
		assertThat(unmatched).as("no unmatched sale in any baseline").isPositive();
	}
}
