package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.reports.model.PnlReport.ByPeriod;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The chart is markup the server writes, so what it writes has to be a number everywhere the
 * file is opened — not only on the host that built it.
 */
class PeriodChartTest {

	private static ByPeriod period(String key, String gain, String cumulative) {
		return new ByPeriod(key, new BigDecimal(gain), new BigDecimal(cumulative), 1,
				BigDecimal.ZERO, 0);
	}

	@Test
	@DisplayName("coordinates and axis labels carry a decimal point on a comma-decimal host")
	void writesNumbersNotLocaleText() {
		Locale original = Locale.getDefault();
		try {
			// German is the account's own locale, and writes 1,5 where SVG needs 1.5.
			Locale.setDefault(Locale.GERMANY);
			String svg = PeriodChart.svg(List.of(
					period("2026-01", "4200.50", "4200.50"),
					period("2026-02", "-1500.25", "2700.25")));

			assertThat(svg).containsPattern("\\d\\.\\dk</text>")
					.doesNotContainPattern("\\d,\\dk</text>");
			// Every coordinate pair, not a sampled one: a comma is the separator between them.
			assertThat(svg).doesNotContainPattern("\\d,\\d\\d?[,\"]");
		}
		finally {
			Locale.setDefault(original);
		}
	}

	@Test
	@DisplayName("a single period is centred rather than drawn at the left edge")
	void centresASinglePeriod() {
		String svg = PeriodChart.svg(List.of(period("2026", "500", "500")));

		// 74 + (860 - 74 - 16) / 2
		assertThat(svg).contains("<polyline class=\"cumline\" points=\"459.0,");
	}

	@Test
	@DisplayName("markers stop once they would merge into the line they sit on")
	void dropsMarkersWhenTheyStopBeingCountable() {
		List<ByPeriod> few = List.of(period("2026-01", "1", "1"), period("2026-02", "1", "2"));
		List<ByPeriod> many = new ArrayList<>();
		for (int index = 1; index <= 41; index++) {
			many.add(period("2026-%03d".formatted(index), "1", String.valueOf(index)));
		}

		assertThat(PeriodChart.svg(few)).contains("<circle");
		assertThat(PeriodChart.svg(many)).doesNotContain("<circle");
	}

	@Test
	@DisplayName("the final period keeps its label, and the one it would overprint gives way")
	void labelsTheFinalPeriodWithoutOverprinting() {
		List<ByPeriod> days = new ArrayList<>();
		for (int index = 1; index <= 26; index++) {
			days.add(period("2026-01-%02d".formatted(index), "1", String.valueOf(index)));
		}

		String svg = PeriodChart.svg(days);

		// Every third period is labelled, so the 25th would have been — one step from the 26th.
		assertThat(svg).contains(">2026-01-26</text>").doesNotContain(">2026-01-25</text>");
		// And the spacing before it is untouched: the crowded label gives way, not the run.
		assertThat(svg).contains(">2026-01-22</text>").contains(">2026-01-19</text>");
	}

	@Test
	@DisplayName("a label one period from the final one gives way at a step of two as well")
	void labelsTheFinalPeriodWithoutOverprintingAtStepTwo() {
		List<ByPeriod> days = new ArrayList<>();
		for (int index = 1; index <= 16; index++) {
			days.add(period("2026-01-%02d".formatted(index), "1", String.valueOf(index)));
		}

		String svg = PeriodChart.svg(days);

		// Every second period is labelled, so the 15th sat one period from the 16th.
		assertThat(svg).contains(">2026-01-16</text>").doesNotContain(">2026-01-15</text>");
		assertThat(svg).contains(">2026-01-13</text>");
		// Ended at the plot edge rather than centred on it, where its tail ran off the chart.
		assertThat(svg).containsPattern("style=\"text-anchor:end\"[^>]*>2026-01-16</text>");
		assertThat(svg).doesNotContainPattern("style=\"text-anchor:end\"[^>]*>2026-01-13</text>");
	}

	@Test
	@DisplayName("a period's bar is scaled on its own axis, not flattened by the running total")
	void scalesPeriodsApartFromTheRunningTotal() {
		String svg = PeriodChart.svg(List.of(
				period("2026-01", "100", "30000"),
				period("2026-02", "-100", "29900")));

		// The gain panel is 130 tall over -116..116 (8% headroom each side): a 100 bar is 56.
		assertThat(svg).contains("height=\"56.0\" fill=\"var(--up)\"")
				.contains("height=\"56.0\" fill=\"var(--down)\"");
	}

	@Test
	@DisplayName("the first and last bars are drawn whole, inside the plot")
	void drawsTheEdgeBarsWhole() {
		String svg = PeriodChart.svg(List.of(
				period("2026-01", "100", "100"),
				period("2026-02", "100", "200"),
				period("2026-03", "100", "300")));

		// 18-wide bars on a plot from 74 to 844: the first starts at the left edge, the last ends
		// at the right one, neither cut in half.
		assertThat(svg).contains("<rect class=\"gainbar\" x=\"74.0\"")
				.contains("<rect class=\"gainbar\" x=\"826.0\"")
				.doesNotContainPattern("class=\"gainbar\"[^>]*width=\"(?!18\\.0\")");
	}

	@Test
	@DisplayName("no periods says so rather than drawing an empty frame")
	void statesAnEmptyChart() {
		assertThat(PeriodChart.svg(List.of())).contains("No sales to plot").doesNotContain("<svg");
	}
}
