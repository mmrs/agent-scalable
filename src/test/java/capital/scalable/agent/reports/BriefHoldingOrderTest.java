package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.ReportFindings;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The order a reader sees is the server's, not the page script's.
 *
 * <p>The brief is mostly read as an attachment, where no script runs. A default sort applied on
 * load is therefore an order only a laptop ever sees — and it was alphabetical, throwing away a
 * ranking the server had already computed.
 */
@DisplayName("holdings are ordered by profit, best first")
class BriefHoldingOrderTest {

	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	private static Verdict holding(String name, String profitPercent) {
		return new Verdict(name + "-isin", name, "TST", Action.HOLD, false,
				new BigDecimal("10"), new BigDecimal("110"), new BigDecimal("100"),
				new BigDecimal("1100"), new BigDecimal("100"),
				profitPercent == null ? null : new BigDecimal(profitPercent),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	private static PortfolioReport reportWith(Verdict... holdings) {
		return new PortfolioReport(LocalDate.of(2026, 8, 22), "EUR", SessionMode.READ_ONLY,
				"MONITOR", new BigDecimal("1000"), new BigDecimal("10"), new BigDecimal("100"),
				new BigDecimal("11.1"), List.of(), List.of(holdings), List.of(),
				ReportFindings.none(), true, LocalTime.NOON, 5, null, null, List.of(), Map.of(),
				WINDOWS, List.of("D1", "D7"));
	}

	@Test
	@DisplayName("the best performer comes first")
	void bestFirst() {
		PortfolioReport report = reportWith(
				holding("Middling", "2.5"),
				holding("Winner", "40.0"),
				holding("Loser", "-18.0"));

		assertThat(report.holdingsByProfit()).extracting(Verdict::name)
				.containsExactly("Winner", "Middling", "Loser");
	}

	@Test
	@DisplayName("a holding with no cost basis sorts last, not as though it were flat")
	void unknownSortsLast() {
		// Treating null as zero files it among the flat holdings, which claims a figure nobody
		// measured — and buries a real loser beneath it.
		PortfolioReport report = reportWith(
				holding("Unknown", null),
				holding("Loser", "-18.0"),
				holding("Winner", "40.0"));

		assertThat(report.holdingsByProfit()).extracting(Verdict::name)
				.containsExactly("Winner", "Loser", "Unknown");
	}
}
