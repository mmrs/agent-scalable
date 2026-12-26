package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.reports.model.PortfolioReport;

import static org.assertj.core.api.Assertions.assertThat;

/** The figures are read as the page opens, so only the stored research carries a time. */
class BriefDatelineTest {

	/** These tests are about other parts of the brief; the columns only need to exist. */
	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	private static final List<String> DEFAULTS = List.of("D1", "D7");

	private static Verdict holding(String isin, String name) {
		return new Verdict(isin, name, "TCK", Action.HOLD, false, new BigDecimal("10"),
				new BigDecimal("100"), new BigDecimal("90"), new BigDecimal("1000"),
				new BigDecimal("100"), new BigDecimal("11.1"), new BigDecimal("7.0"),
				new BigDecimal("-10.0"), null, null, null, null, null);
	}

	private static PortfolioReport report(LocalTime at, long calls, int holdings) {
		List<Verdict> all = IntStream.range(0, holdings)
				.mapToObj(i -> holding("US" + i, "Name " + i)).toList();
		return new PortfolioReport(LocalDate.of(2026, 8, 9), "EUR", SessionMode.READ_ONLY,
				"MONITOR", new BigDecimal("1000"), new BigDecimal("10"), new BigDecimal("100"),
				new BigDecimal("11.1"), List.of(), all, List.of(),
				at, calls, null, null, List.of(), Map.of(), WINDOWS, DEFAULTS);
	}

	@Test
	@DisplayName("the overview names no moment: the page states how old its data is")
	void datelineNamesTheMoment() {
		assertThat(report(LocalTime.of(16, 17), 4, 24).dateline())
				.isEqualTo("24 holdings");
	}

	@Test
	@DisplayName("the holding count is what the brief actually lists")
	void holdingCountIsTheRowCount() {
		// Counted from the rows rather than passed in, so the sentence and the table cannot
		// disagree — which is the only way this line can lie.
		assertThat(report(LocalTime.NOON, 5, 3).dateline()).contains("3 holdings");
		assertThat(report(LocalTime.NOON, 5, 0).dateline()).contains("0 holdings");
	}

	@Test
	@DisplayName("the brief never claims CLI calls: it reads the stored snapshot")
	void noCallCount() {
		assertThat(report(LocalTime.NOON, 9, 1).dateline()).doesNotContain("CLI call");
	}
}
