package capital.scalable.agent.reports;

import java.time.LocalTime;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.NormaliserService;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.reports.model.PortfolioReport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Today's move, and the difference between not moving and not being told.
 *
 * <p>No previous close has been recorded on this account since 31 July: of 818 snapshots, the 28
 * that carry a value all fall on 30 or 31 July, so the day-change row currently reads as a dash in
 * both systems.
 *
 * <p>That makes the null path the normal one and the interesting one: summing over holdings that
 * lack the field and calling the result zero would print a confident "0.00% today" every single
 * day — a fabricated figure rather than a missing one.
 */
class DayChangeTest {

	/** These tests are about other parts of the brief; the columns only need to exist. */
	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	private static final List<String> DEFAULTS = List.of("D1", "D7");

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static Holding holding(String isin, String quantity, String price,
			String previousClose) {
		return new Holding(isin, "Name " + isin, "TCK", new BigDecimal(quantity),
				new BigDecimal(price), new BigDecimal("50"), "EUR",
				previousClose == null ? null : new BigDecimal(previousClose));
	}

	private static PortfolioService.Snapshot snapshotOf(Holding... holdings) {
		return new PortfolioService.Snapshot(SessionMode.READ_ONLY, "MONITOR", "EUR",
				List.of(), List.of(holdings), List.of(), List.of(),
				new BigDecimal("1000"), new BigDecimal("10"), 4);
	}

	@Nested
	@DisplayName("one holding")
	class OneHolding {

		@Test
		@DisplayName("the day's move is measured from the previous close")
		void movePercent() {
			Holding rose = holding("US1", "10", "110", "100");

			assertThat(rose.dayChangePercent()).isEqualByComparingTo("10");
			assertThat(rose.dayChangeAbsolute()).isEqualByComparingTo("100");
		}

		@Test
		@DisplayName("a fall is negative in both figures")
		void moveDown() {
			Holding fell = holding("US1", "10", "90", "100");

			assertThat(fell.dayChangePercent()).isEqualByComparingTo("-10");
			assertThat(fell.dayChangeAbsolute()).isEqualByComparingTo("-100");
		}

		@Test
		@DisplayName("no previous close means no answer, not a zero move")
		void unknownIsNotFlat() {
			Holding unknown = holding("US1", "10", "110", null);

			assertThat(unknown.dayChangePercent()).isNull();
			assertThat(unknown.dayChangeAbsolute()).isNull();
		}

		@Test
		@DisplayName("a zero or negative previous close yields no percentage")
		void zeroPreviousCloseIsNotDividedBy() {
			assertThat(holding("US1", "10", "110", "0").dayChangePercent()).isNull();
		}

		@Test
		@DisplayName("an unchanged price is a real zero, distinct from unknown")
		void flatIsZero() {
			assertThat(holding("US1", "10", "100", "100").dayChangePercent())
					.isEqualByComparingTo("0");
		}
	}

	@Nested
	@DisplayName("the portfolio")
	class Portfolio {

		@Test
		@DisplayName("nothing reporting a previous close means the row cannot be stated")
		void noneReportingIsNull() {
			// The live case since 31 July. Zero here would be a fabricated figure on every brief.
			PortfolioService.Snapshot snapshot = snapshotOf(
					holding("US1", "10", "110", null),
					holding("US2", "5", "40", null));

			assertThat(snapshot.dayChangeAbsolute()).isNull();
			assertThat(snapshot.dayChangePercent()).isNull();
		}

		@Test
		@DisplayName("the move sums only what actually reported one")
		void partialReportingSumsTheMovers() {
			PortfolioService.Snapshot snapshot = snapshotOf(
					holding("US1", "10", "110", "100"),     // +100
					holding("US2", "5", "40", null));       // no opinion

			assertThat(snapshot.dayChangeAbsolute()).isEqualByComparingTo("100");
			// Measured against what those positions opened at (10 × 100), not the whole portfolio.
			assertThat(snapshot.dayChangePercent()).isEqualByComparingTo("10");
		}

		@Test
		@DisplayName("gains and losses net out rather than being counted as magnitude")
		void gainsAndLossesNet() {
			PortfolioService.Snapshot snapshot = snapshotOf(
					holding("US1", "10", "110", "100"),     // +100
					holding("US2", "10", "90", "100"));     // -100

			assertThat(snapshot.dayChangeAbsolute()).isEqualByComparingTo("0");
			assertThat(snapshot.dayChangePercent()).isEqualByComparingTo("0");
		}
	}

	@Nested
	@DisplayName("reading it from the broker")
	class Reading {

		@Test
		@DisplayName("a previous close is taken under any of the names the broker uses")
		void previousCloseIsRead() throws Exception {
			String body = """
					{"items":[{"isin":"US1","name":"Alpha","quantity":10,
					  "quote_mid_price":110,"fifo_price":50,"previousClose":100}]}""";

			Holding holding = new NormaliserService()
					.normaliseHoldings(MAPPER.readTree(body), "EUR").holdings().get(0);

			assertThat(holding.previousClose()).isEqualByComparingTo("100");
			assertThat(holding.dayChangePercent()).isEqualByComparingTo("10");
		}

		@Test
		@DisplayName("a day-change percentage is turned back into a level")
		void percentageIsDerived() throws Exception {
			// Some shapes carry the move instead of the level. Deriving one from the other is
			// exact arithmetic, so both shapes must produce the same figure.
			String body = """
					{"items":[{"isin":"US1","name":"Alpha","quantity":10,
					  "quote_mid_price":110,"fifo_price":50,"dayChangePercent":10}]}""";

			Holding holding = new NormaliserService()
					.normaliseHoldings(MAPPER.readTree(body), "EUR").holdings().get(0);

			assertThat(holding.previousClose()).isEqualByComparingTo("100");
		}

		@Test
		@DisplayName("neither field present leaves it unknown rather than guessed")
		void absentStaysAbsent() throws Exception {
			String body = """
					{"items":[{"isin":"US1","name":"Alpha","quantity":10,
					  "quote_mid_price":110,"fifo_price":50}]}""";

			assertThat(new NormaliserService().normaliseHoldings(MAPPER.readTree(body), "EUR")
					.holdings().get(0).previousClose()).isNull();
		}

		@Test
		@DisplayName("a -100% day has no previous close to derive")
		void minusOneHundredPercentIsRefused() throws Exception {
			// The division has no answer there, and inventing one would produce an infinity
			// dressed as a price.
			String body = """
					{"items":[{"isin":"US1","name":"Alpha","quantity":10,
					  "quote_mid_price":110,"fifo_price":50,"dayChangePercent":-100}]}""";

			assertThat(new NormaliserService().normaliseHoldings(MAPPER.readTree(body), "EUR")
					.holdings().get(0).previousClose()).isNull();
		}
	}

	@Test
	@DisplayName("the position value is the broker's figure, not one recomputed from it")
	void valuePrefersTheBrokersOwnFigure() throws Exception {
		// 9 x 306.575 is 2759.175; the broker says 2759.18. Verified against the live account
		// under 10.9, where the two systems agreed on every verdict and differed only here.
		// Publishing the computed one would disagree with the Scalable app for no gain.
		String body = """
				{"items":[{"isin":"US1","name":"Alphabet","quantity":9,
				  "quote_mid_price":306.575,"fifo_price":250,"valuation":2759.18}]}""";

		Holding holding = new NormaliserService()
				.normaliseHoldings(MAPPER.readTree(body), "EUR").holdings().get(0);

		assertThat(holding.value()).isEqualByComparingTo("2759.18");
	}

	@Test
	@DisplayName("with no reported value it falls back to quantity times price")
	void valueFallsBackToTheProduct() throws Exception {
		// The broker does not always send one, and a blank cell is worse than an exact product.
		String body = """
				{"items":[{"isin":"US1","name":"Alphabet","quantity":9,
				  "quote_mid_price":100,"fifo_price":50}]}""";

		assertThat(new NormaliserService().normaliseHoldings(MAPPER.readTree(body), "EUR")
				.holdings().get(0).value()).isEqualByComparingTo("900");
	}

	@Test
	@DisplayName("the brief says so when the move is unknown, rather than omitting the row")
	void theBriefStatesTheAbsence() {
		// An omitted row reads as "nothing to report today". A dash reads as "not reported",
		// which is what is true.
		PortfolioReport report = new PortfolioReport(LocalDate.of(2026, 8, 9), "EUR",
				SessionMode.READ_ONLY, "MONITOR", new BigDecimal("1000"), new BigDecimal("10"),
				new BigDecimal("100"), new BigDecimal("11.1"), List.of(), List.of(), List.of(),
				ReportFindings.none(), true, LocalTime.NOON, 4, null, null, List.of(), Map.of(), WINDOWS, DEFAULTS);

		assertThat(report.hasDayChange()).isFalse();
	}
}
