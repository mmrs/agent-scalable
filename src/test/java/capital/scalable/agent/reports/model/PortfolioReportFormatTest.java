package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.portfolio.model.PriceWindow;

import static org.assertj.core.api.Assertions.assertThat;

/** The brief's own formatting and grouping: every figure on it still comes from the server. */
class PortfolioReportFormatTest {

	private static Verdict holding(String name, Action action, String value, String sellAt, String buyAt) {
		return new Verdict("ISIN-" + name, name, null, action, false, BigDecimal.TEN, BigDecimal.ONE,
				BigDecimal.ONE, new BigDecimal(value), null, BigDecimal.ONE, new BigDecimal("5.0"),
				new BigDecimal("-7.0"), sellAt == null ? null : new BigDecimal(sellAt),
				buyAt == null ? null : new BigDecimal(buyAt), null, Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	private static PortfolioReport report(List<Verdict> holdings) {
		return new PortfolioReport(LocalDate.of(2026, 10, 16), "EUR", SessionMode.READ_ONLY, "MONITOR",
				BigDecimal.ONE, null, null, null,
				holdings.stream().filter(Verdict::actionable).toList(), holdings, List.of(),
				ReportFindings.none(), true, LocalTime.NOON, 1, null, null, List.of(), Map.of(),
				PriceWindow.from(List.of(1)), List.of("D1"));
	}

	@Test
	@DisplayName("money rounds half up to two places, cents included")
	void formatsMoney() {
		PortfolioReport report = report(List.of());

		assertThat(report.money(new BigDecimal("67.233333"))).isEqualTo("€67.23");
		assertThat(report.money(new BigDecimal("219.975"))).isEqualTo("€219.98");
		assertThat(report.money(new BigDecimal("28474"))).isEqualTo("€28,474.00");
		assertThat(report.money(new BigDecimal("0.45"))).isEqualTo("€0.45");
		assertThat(report.money(new BigDecimal("-0.5"))).isEqualTo("-€0.50");
		assertThat(report.money(new BigDecimal("-0.001"))).isEqualTo("€0.00");
		assertThat(report.money(new BigDecimal("-16526.18"))).isEqualTo("-€16,526.18");
		assertThat(report.money(null)).isEqualTo("—");
		assertThat(report.figure(new BigDecimal("0.4602"))).isEqualTo("0.46");
	}

	@Test
	@DisplayName("a price keeps four places only while it reads below one unit")
	void formatsPrices() {
		PortfolioReport report = report(List.of());

		assertThat(report.price(new BigDecimal("0.652208"))).isEqualTo("€0.6522");
		assertThat(report.price(new BigDecimal("0.99996"))).isEqualTo("€1.00");
		assertThat(report.price(new BigDecimal("-0.00001"))).isEqualTo("€0.00");
		assertThat(report.price(new BigDecimal("70.5966"))).isEqualTo("€70.60");
		assertThat(report.priceFigure(new BigDecimal("0.4602"))).isEqualTo("0.4602");
		assertThat(report.price(null)).isEqualTo("—");
		assertThat(report.priceFigure(null)).isEqualTo("—");
	}

	@Test
	@DisplayName("a signal states the rule that fired, and nothing when the line is unknown")
	void statesTheRule() {
		PortfolioReport report = report(List.of());

		assertThat(report.ruleFor(holding("A", Action.SELL, "1", "70.5966", null)))
				.isEqualTo("sell rule +5% · line €70.60");
		assertThat(report.ruleFor(holding("B", Action.BUY, "1", null, "67.0828")))
				.isEqualTo("buy rule -7% · line €67.08");
		assertThat(report.ruleFor(holding("C", Action.SELL, "1", null, null))).isEmpty();
	}

	@Test
	@DisplayName("signals keep the server's order within each side")
	void groupsSignals() {
		Verdict first = holding("First", Action.BUY, "1", null, "1");
		Verdict sell = holding("Sell", Action.SELL, "1", "1", null);
		Verdict second = holding("Second", Action.BUY, "1", null, "1");
		PortfolioReport report = report(List.of(first, sell, second));

		assertThat(report.actionableBuys()).containsExactly(first, second);
		assertThat(report.actionableSells()).containsExactly(sell);
	}

	@Test
	@DisplayName("allocation names the six largest and sums the rest on the server")
	void allocatesByValue() {
		List<Verdict> holdings = new ArrayList<>();
		for (int index = 1; index <= 8; index++) {
			holdings.add(holding("H" + index, Action.HOLD, String.valueOf(index * 100), null, null));
		}

		List<PortfolioReport.Slice> slices = report(holdings).allocation();

		assertThat(slices).extracting(PortfolioReport.Slice::name)
				.containsExactly("H8", "H7", "H6", "H5", "H4", "H3", "2 others");
		// 200 + 100 of a 3,600 total.
		assertThat(slices.get(6).value()).isEqualByComparingTo("300");
		assertThat(slices.get(6).share()).isEqualByComparingTo("8.333");
		assertThat(slices.get(6).count()).isEqualTo(2);
	}

	@Test
	@DisplayName("a single holding past the six is named rather than called one other")
	void namesASingleRemainder() {
		List<Verdict> holdings = new ArrayList<>();
		for (int index = 1; index <= 7; index++) {
			holdings.add(holding("H" + index, Action.HOLD, String.valueOf(index * 100), null, null));
		}

		assertThat(report(holdings).allocation()).extracting(PortfolioReport.Slice::name)
				.containsExactly("H7", "H6", "H5", "H4", "H3", "H2", "H1");
	}

	@Test
	@DisplayName("no allocation is drawn when nothing has a value")
	void skipsAnEmptyAllocation() {
		assertThat(report(List.of()).allocation()).isEmpty();
	}
}
