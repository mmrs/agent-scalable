package capital.scalable.agent.broker.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.model.Holding;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Normalisation is where a missing figure could quietly become a zero, and a zero here becomes a
 * confident verdict about money that does not exist.
 */
class NormaliserServiceTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final NormaliserService normaliser = new NormaliserService();

	private NormaliserService.Result holdings(String json) {
		return this.normaliser.normaliseHoldings(MAPPER.readTree(json), "EUR");
	}

	@Nested
	@DisplayName("against the shipped fixtures")
	class RealFixtures {

		private JsonNode fixture(String name) {
			Path path = Path.of("tests", "fixtures", name).toAbsolutePath().normalize();
			try {
				return MAPPER.readTree(Files.readString(path));
			}
			catch (IOException ex) {
				throw new IllegalStateException("fixture " + name + " unreadable", ex);
			}
		}

		@Test
		@DisplayName("the real holdings envelope yields holdings")
		void realHoldingsParse() {
			NormaliserService.Result result = NormaliserServiceTest.this.normaliser
					.normaliseHoldings(fixture("broker-holdings.json").get("data"), "EUR");

			assertThat(result.holdings()).isNotEmpty();
			assertThat(result.holdings()).allSatisfy(holding -> {
				assertThat(holding.isin()).isNotBlank();
				assertThat(holding.price()).isNotNull();
				assertThat(holding.quantity()).isNotNull();
			});
		}

		@Test
		@DisplayName("the real watchlist envelope yields watch items")
		void realWatchlistParses() {
			assertThat(NormaliserServiceTest.this.normaliser
					.watchlistOf(fixture("broker-watchlist.json").get("data"), "EUR").items())
					.isNotEmpty();
		}

		@Test
		@DisplayName("a watchlist row with no price is dropped, not carried as null")
		void unpricedWatchRowIsDropped() {
			// The brief template formats every watch price unconditionally, so one quoteless row
			// took down the whole portfolio report. Python called these rows noise and skipped
			// them; so do we.
			assertThat(NormaliserServiceTest.this.normaliser.watchlistOf(
					MAPPER.readTree("{\"items\": ["
							+ "{\"isin\": \"US1\", \"name\": \"Priced\", \"price\": 10},"
							+ "{\"isin\": \"US2\", \"name\": \"Quoteless\"}]}"),
					"EUR").items())
					.hasSize(1)
					.allSatisfy(item -> assertThat(item.price()).isNotNull());
		}
	}

	@Nested
	@DisplayName("what never reaches the engine")
	class Excluded {

		@Test
		@DisplayName("an unpriced holding becomes an issue and no holding at all")
		void unpricedBecomesAnIssue() {
			// The Python baselines put such an instrument in `issues` and in neither `holdings`
			// nor `verdicts`; evaluating it into a verdict full of nulls would be a divergence
			// every per-verdict assertion would still pass.
			NormaliserService.Result result = holdings("""
					{"items": [{"isin": "X", "name": "No Quote", "quantity": 10}]}""");

			assertThat(result.holdings()).isEmpty();
			assertThat(result.issues()).hasSize(1);
			assertThat(result.issues().get(0)).contains("No Quote", "excluded from all signals");
		}

		@Test
		@DisplayName("a zero-quantity position is dropped silently, not reported")
		void zeroQuantityIsSilent() {
			// A fully sold position lingers in the response; there is nothing to say about it.
			NormaliserService.Result result = holdings("""
					{"items": [{"isin": "X", "name": "Sold Out", "quantity": 0, "price": 10}]}""");

			assertThat(result.holdings()).isEmpty();
			assertThat(result.issues()).isEmpty();
		}
	}

	@Nested
	@DisplayName("deriving what is missing")
	class Derivation {

		@Test
		@DisplayName("a valuation without a unit price still yields one")
		void priceFromValuation() {
			NormaliserService.Result result = holdings("""
					{"items": [{"isin": "X", "name": "Y", "quantity": 4, "valuation": 100}]}""");

			assertThat(result.holdings()).hasSize(1);
			assertThat(result.holdings().get(0).price()).isEqualByComparingTo("25");
		}

		@Test
		@DisplayName("a zero valuation does not become a zero price")
		void zeroValuationIsNotAPrice() {
			NormaliserService.Result result = holdings("""
					{"items": [{"isin": "X", "name": "Y", "quantity": 4, "valuation": 0}]}""");

			assertThat(result.holdings()).isEmpty();
			assertThat(result.issues()).hasSize(1);
		}
	}

	@Nested
	@DisplayName("absent is not zero")
	class AbsentValues {

		@Test
		@DisplayName("a missing cost basis stays null rather than becoming zero")
		void missingCostIsNull() {
			Holding holding = holdings("""
					{"items": [{"isin": "X", "name": "Y", "quantity": 1, "price": 10}]}""")
					.holdings().get(0);

			assertThat(holding.averageCost()).isNull();
			// And so the engine reports no percentage rather than an infinite return.
			assertThat(holding.unrealizedPercent()).isNull();
		}

		@Test
		@DisplayName("a non-numeric value is absent, never zero")
		void nonNumericIsNull() {
			Holding holding = holdings("""
					{"items": [{"isin": "X", "name": "Y", "quantity": 1, "price": 10,
					            "fifo_price": "n/a"}]}""").holdings().get(0);

			assertThat(holding.averageCost()).isNull();
		}
	}

	@Nested
	@DisplayName("shape tolerance")
	class Shapes {

		@Test
		@DisplayName("the nested result envelope is unwrapped")
		void nestedResult() {
			assertThat(holdings("""
					{"result": {"items": [{"isin": "X", "name": "Y", "quantity": 1, "price": 5}]}}""")
					.holdings()).hasSize(1);
		}

		@Test
		@DisplayName("a bare array is accepted")
		void bareArray() {
			assertThat(holdings("""
					[{"isin": "X", "name": "Y", "quantity": 1, "price": 5}]""").holdings()).hasSize(1);
		}

		@Test
		@DisplayName("an empty or unrecognised envelope yields nothing rather than failing")
		void emptyEnvelope() {
			assertThat(holdings("{}").holdings()).isEmpty();
			assertThat(holdings("""
					{"unexpected": 1}""").holdings()).isEmpty();
		}

		@Test
		@DisplayName("the instrument currency wins over the base currency")
		void currencyPreference() {
			assertThat(holdings("""
					{"items": [{"isin": "X", "name": "Y", "quantity": 1, "price": 5,
					            "quote_currency": "USD"}]}""").holdings().get(0).currency())
					.isEqualTo("USD");
		}
	}

	@Test
	@DisplayName("holdings and issues together account for every position in the response")
	void nothingVanishes() {
		NormaliserService.Result result = holdings("""
				{"items": [
				  {"isin": "A", "name": "Priced", "quantity": 1, "price": 5},
				  {"isin": "B", "name": "Unpriced", "quantity": 2},
				  {"isin": "C", "name": "Sold", "quantity": 0, "price": 5}
				]}""");

		// Two of the three are accounted for; the sold-out one is deliberately not.
		assertThat(result.holdings()).hasSize(1);
		assertThat(result.issues()).hasSize(1);
		assertThat(List.of(result.holdings().size(), result.issues().size())).containsExactly(1, 1);
	}
}
