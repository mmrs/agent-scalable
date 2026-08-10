package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import capital.scalable.agent.broker.SessionMode;
import capital.scalable.agent.engine.RealizedLedger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The realized report's period breakdown and its running total.
 *
 * <p>The cumulative column is the part worth testing rather than eyeballing: it depends on the
 * order of the whole series, so it is the one figure in the report that can be individually
 * plausible on every row and wrong as a column.
 */
class PnlPeriodsTest {

	private static RealizedLedger.Sale sale(String when, String isin, String name,
			String proceeds, String cost) {
		return new RealizedLedger.Sale(LocalDate.parse(when), isin, name, new BigDecimal("1"),
				new BigDecimal(proceeds), new BigDecimal(cost));
	}

	private static PnlReport reportOf(RealizedLedger.Sale... sales) {
		return PnlReport.from(LocalDate.of(2026, 8, 9), SessionMode.READ_ONLY, "MONITOR",
				new RealizedLedger.Report(List.of(sales), List.of(), "EUR"));
	}

	@Test
	@DisplayName("the running total accumulates oldest-first while the table reads newest-first")
	void cumulativeAccumulatesForwards() {
		PnlReport report = reportOf(
				sale("2026-01-15", "A", "Alpha", "110", "100"),     // +10
				sale("2026-02-15", "A", "Alpha", "220", "200"),     // +20
				sale("2026-03-15", "A", "Alpha", "330", "300"));    // +30

		List<PnlReport.ByPeriod> months = report.byMonth();

		assertThat(months).extracting(PnlReport.ByPeriod::key)
				.as("newest first, the way every other table in this report reads")
				.containsExactly("2026-03", "2026-02", "2026-01");
		assertThat(months.get(0).cumulative()).isEqualByComparingTo("60");
		assertThat(months.get(1).cumulative()).isEqualByComparingTo("30");
		assertThat(months.get(2).cumulative()).isEqualByComparingTo("10");
	}

	@Test
	@DisplayName("the newest row's cumulative is the report total")
	void newestCumulativeIsTheTotal() {
		// The one cross-check a reader will actually make, so it must hold by construction.
		PnlReport report = reportOf(
				sale("2025-11-02", "A", "Alpha", "150", "100"),
				sale("2026-04-02", "B", "Beta", "80", "120"),
				sale("2026-04-20", "A", "Alpha", "300", "250"));

		assertThat(report.byMonth().get(0).cumulative()).isEqualByComparingTo(report.total());
		assertThat(report.byYear().get(0).cumulative()).isEqualByComparingTo(report.total());
	}

	@Test
	@DisplayName("months sort by date, not by the text of a ragged key")
	void monthsSortChronologically() {
		// "2026-9" would sort after "2026-10" and put the running total out of order while every
		// individual row still looked right.
		PnlReport report = reportOf(
				sale("2026-09-01", "A", "Alpha", "110", "100"),
				sale("2026-10-01", "A", "Alpha", "230", "200"));

		assertThat(report.byMonth()).extracting(PnlReport.ByPeriod::key)
				.containsExactly("2026-10", "2026-09");
		assertThat(report.byMonth().get(0).cumulative()).isEqualByComparingTo("40");
	}

	@Test
	@DisplayName("sales in the same period are summed, not listed twice")
	void samePeriodIsMerged() {
		PnlReport report = reportOf(
				sale("2026-05-04", "A", "Alpha", "110", "100"),
				sale("2026-05-19", "B", "Beta", "220", "200"));

		assertThat(report.byMonth()).hasSize(1);
		assertThat(report.byMonth().get(0).sales()).isEqualTo(2);
		assertThat(report.byMonth().get(0).gain()).isEqualByComparingTo("30");
	}

	@Test
	@DisplayName("an instrument carries its proceeds and cost, not only the difference")
	void instrumentCarriesBothSides() {
		// €10 realized says nothing about whether it came from €1,010 against €1,000 or €20
		// against €10, and those are different facts about a position.
		PnlReport report = reportOf(
				sale("2026-05-04", "A", "Alpha", "1010", "1000"),
				sale("2026-06-04", "A", "Alpha", "20", "10"));

		PnlReport.ByInstrument alpha = report.byInstrument().get(0);
		assertThat(alpha.proceeds()).isEqualByComparingTo("1030");
		assertThat(alpha.cost()).isEqualByComparingTo("1010");
		assertThat(alpha.gain()).isEqualByComparingTo("20");
		assertThat(alpha.proceeds().subtract(alpha.cost()))
				.as("the three must agree, or one of them is decoration")
				.isEqualByComparingTo(alpha.gain());
	}

	@Test
	@DisplayName("a loss carries through both breakdowns")
	void lossesAreNotSwallowed() {
		PnlReport report = reportOf(sale("2026-05-04", "A", "Alpha", "80", "100"));

		assertThat(report.byMonth().get(0).gain()).isEqualByComparingTo("-20");
		assertThat(report.byMonth().get(0).cumulative()).isEqualByComparingTo("-20");
		assertThat(report.byInstrument().get(0).gain()).isEqualByComparingTo("-20");
	}

	@Test
	@DisplayName("no sales means no periods, rather than a zero row")
	void emptyIsEmpty() {
		PnlReport report = reportOf();

		assertThat(report.byMonth()).isEmpty();
		assertThat(report.byYear()).isEmpty();
		assertThat(report.hasSales()).isFalse();
	}
}
