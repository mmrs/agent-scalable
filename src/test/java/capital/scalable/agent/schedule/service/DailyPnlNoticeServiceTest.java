package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.reports.model.PnlReport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the close notice says, and what it refuses to say.
 *
 * <p>The composition is tested rather than the schedule: the firing time is a cron in
 * {@code application.yaml}, and what matters about this message is that a figure on a phone
 * matches the figure in the report — and that a day nobody traded reads as one.
 */
class DailyPnlNoticeServiceTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 9, 22);

	private static RealizedLedgerService.Sale sale(String when, String proceeds, String cost,
			String tax) {
		return new RealizedLedgerService.Sale(LocalDate.parse(when), "US30303M1027",
				"Meta Platforms A", new BigDecimal("1"), new BigDecimal(proceeds),
				new BigDecimal(cost), tax == null ? null : new BigDecimal(tax));
	}

	private static PnlReport reportOf(RealizedLedgerService.Sale... sales) {
		return PnlReport.from(TODAY, LocalTime.of(23, 15), SessionMode.READ_ONLY, "MONITOR",
				new RealizedLedgerService.Report(List.of(sales), List.of(), "EUR"), 0);
	}

	@Test
	@DisplayName("a trading day reports its realized figure and the sales behind it")
	void reportsTheDay() {
		PnlReport report = reportOf(
				sale("2026-09-22", "615.30", "471.15", "24.50"),
				sale("2026-09-22", "614.40", "471.15", "24.30"),
				sale("2026-09-21", "500.00", "400.00", "16.00"));

		String text = DailyPnlNoticeService
				.compose(report, true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		// Only today's two sales, never the whole ledger: the message names a day.
		assertThat(text).contains("+€287.40").contains("2 sales");
		// Yesterday's sale belongs to the running line, not to the day's.
		assertThat(text).contains("September 2026 so far: +€387.40");
	}

	@Test
	@DisplayName("the running period is the configured one, not a fixed year-to-date")
	void readsTheDayAgainstTheConfiguredPeriod() {
		PnlReport report = reportOf(
				sale("2026-09-22", "615.30", "471.15", "24.50"),
				sale("2026-09-21", "500.00", "400.00", "16.00"),
				sale("2026-03-02", "200.00", "150.00", "8.00"));

		// The same report, three ways: each line names its own period and sums only that period.
		assertThat(DailyPnlNoticeService
				.compose(report, true, true, List.of(), PnlReport.Granularity.WEEK))
				.get().asString().contains("Week 39 so far: +€244.15");
		assertThat(DailyPnlNoticeService
				.compose(report, true, true, List.of(), PnlReport.Granularity.MONTH))
				.get().asString().contains("September 2026 so far: +€244.15");
		assertThat(DailyPnlNoticeService
				.compose(report, true, true, List.of(), PnlReport.Granularity.YEAR))
				.get().asString().contains("2026 so far: +€294.15");
	}

	@Test
	@DisplayName("a losing day is not dressed up as a gain")
	void reportsALoss() {
		String text = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "400.00", "471.15", null)),
						true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		assertThat(text).contains("📉").contains("-€71.15").doesNotContain("+€71.15");
	}

	@Test
	@DisplayName("it states no tax figure, but still warns when the day's own is provisional")
	void warnsOnUnreportedTaxAndStatesNoFigure() {
		// Two lines by the user's ask on 24.09.2026, and the withheld figure was the third that
		// went — `report_pnl` is where tax is read. The warning stayed because it is not a
		// figure: a day with unreported sales can restate itself later with no new trades.
		String mixed = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "615.30", "471.15", "24.50"),
						sale("2026-09-22", "614.40", "471.15", null)),
						true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();
		String known = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "615.30", "471.15", "24.50")),
						true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		assertThat(mixed).contains("⚠️ Tax not yet reported for 1 of 2 sales")
				.doesNotContain("withheld").doesNotContain("🔎");
		assertThat(known).as("a fully reported day says nothing about tax at all")
				.doesNotContain("Tax").doesNotContain("withheld").doesNotContain("24.50");
	}

	@Test
	@DisplayName("redacted, the notice keeps its shape and loses every figure")
	void redactsAmounts() {
		String text = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "615.30", "471.15", "24.50")),
						false, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		// The posture every verdict alert has unconditionally, offered here as a choice — so what
		// it must guarantee is that no amount survives it.
		assertThat(text).contains("A profit day over 1 sale")
				.doesNotContain("144.15").doesNotContain("24.50").doesNotContain("€");
	}

	@Test
	@DisplayName("a day with no sales says so, or says nothing, as configured")
	void handlesAQuietDay() {
		PnlReport nothingToday = reportOf(sale("2026-09-21", "500.00", "400.00", "16.00"));

		assertThat(DailyPnlNoticeService
				.compose(nothingToday, true, true, List.of(), PnlReport.Granularity.MONTH))
				.get().asString().contains("No sales today")
				.as("the month it sits in is what makes a quiet day worth reading")
				.contains("September 2026 so far: +€100.00");
		assertThat(DailyPnlNoticeService
				.compose(nothingToday, true, false, List.of(), PnlReport.Granularity.MONTH))
				.as("switched off, a quiet day produces no message at all rather than an empty one")
				.isEqualTo(Optional.empty());
	}

	@Test
	@DisplayName("a closing week, month and year each get their own line, longest last")
	void reportsClosingPeriods() {
		PnlReport report = reportOf(
				sale("2026-09-22", "615.30", "471.15", "24.50"),
				sale("2026-09-21", "500.00", "400.00", "16.00"),
				sale("2026-09-02", "300.00", "250.00", "8.00"),
				sale("2026-03-02", "200.00", "150.00", "8.00"));

		String text = DailyPnlNoticeService.compose(report, true, true,
				List.of(PnlReport.Granularity.WEEK, PnlReport.Granularity.MONTH,
						PnlReport.Granularity.YEAR),
				PnlReport.Granularity.MONTH).orElseThrow();

		// The week holds the 21st and 22nd, the month adds the 2nd, the year adds March.
		assertThat(text).contains("🏁 Week 39 closed: +€244.15 over 2 sales");
		assertThat(text).contains("🏁 September 2026 closed: +€294.15 over 3 sales");
		assertThat(text).contains("🏁 2026 closed: +€344.15 over 4 sales");
		assertThat(text.indexOf("Week 39")).isLessThan(text.indexOf("September 2026"));
		assertThat(text.indexOf("September 2026")).isLessThan(text.indexOf("2026 closed"));
		assertThat(text).as("the running month-to-date gives way to the month's own result")
				.doesNotContain("so far");
	}

	@Test
	@DisplayName("a week can close on a day nothing sold, and still be reported")
	void reportsAClosingPeriodOnAQuietDay() {
		String text = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-21", "500.00", "400.00", "16.00")),
						true, true, List.of(PnlReport.Granularity.WEEK),
						PnlReport.Granularity.MONTH)
				.orElseThrow();

		assertThat(text).contains("No sales today").contains("🏁 Week 39 closed: +€100.00");
	}

	@Test
	@DisplayName("redacted, a closing line carries its direction and no figure")
	void redactsClosingPeriods() {
		String text = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "400.00", "471.15", null)),
						false, true, List.of(PnlReport.Granularity.WEEK),
						PnlReport.Granularity.MONTH)
				.orElseThrow();

		assertThat(text).contains("🏁 Week 39 closed: A losing period over 1 sale")
				.doesNotContain("71.15").doesNotContain("€");
	}

	@Test
	@DisplayName("a period closes on the last trading day inside it, never the calendar's own")
	void findsTheClosingPeriods() {
		List<java.time.DayOfWeek> week = List.of(java.time.DayOfWeek.MONDAY,
				java.time.DayOfWeek.TUESDAY, java.time.DayOfWeek.WEDNESDAY,
				java.time.DayOfWeek.THURSDAY, java.time.DayOfWeek.FRIDAY);
		List<PnlReport.Granularity> all = List.of(PnlReport.Granularity.WEEK,
				PnlReport.Granularity.MONTH, PnlReport.Granularity.YEAR);

		// Tuesday: nothing ends. Friday: the week does, because the next trading day is Monday.
		assertThat(DailyPnlNoticeService.closing(LocalDate.of(2026, 9, 22), week, all)).isEmpty();
		assertThat(DailyPnlNoticeService.closing(LocalDate.of(2026, 9, 25), week, all))
				.containsExactly(PnlReport.Granularity.WEEK);

		// 30.09.2026 is a Wednesday — the month ends midweek, and the week does not.
		assertThat(DailyPnlNoticeService.closing(LocalDate.of(2026, 9, 30), week, all))
				.containsExactly(PnlReport.Granularity.MONTH);

		// 31.12.2026 is a Thursday: the year and the month end, the ISO week runs into 2027.
		assertThat(DailyPnlNoticeService.closing(LocalDate.of(2026, 12, 31), week, all))
				.containsExactly(PnlReport.Granularity.MONTH, PnlReport.Granularity.YEAR);

		// Nothing wanted, nothing found — the configured list is what decides.
		assertThat(DailyPnlNoticeService.closing(LocalDate.of(2026, 9, 25), week, List.of()))
				.isEmpty();
	}

	@Test
	@DisplayName("the running line is carried even when it restates the day")
	void keepsTheRunningLineOnTheMonthsFirstDay() {
		// The first trading day of a month: month-to-date and the day are the same sales, so the
		// figure appears twice. Kept deliberately — two lines on every message was the ask, and a
		// line that comes and goes is the case variation it was meant to remove.
		String only = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "615.30", "471.15", "24.50")),
						true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		assertThat(only).contains("+€144.15 over 1 sale")
				.contains("September 2026 so far: +€144.15");

		String more = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "615.30", "471.15", "24.50"),
						sale("2026-09-08", "500.00", "400.00", "16.00")),
						true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		assertThat(more).contains("September 2026 so far: +€244.15");
	}

	@Test
	@DisplayName("a month that has not traded at all has no running line, never a zero")
	void omitsTheRunningLineWhenThePeriodIsEmpty() {
		// Empty and zero are different claims: a month with no sales has no row, and printing
		// +€0.00 would report a flat month rather than an untraded one.
		String text = DailyPnlNoticeService
				.compose(reportOf(sale("2026-03-02", "200.00", "150.00", "8.00")),
						true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		assertThat(text).contains("No sales today").doesNotContain("so far");
	}

	@Test
	@DisplayName("the heading is bold, and the day's figure follows it directly")
	void formatsTheHeading() {
		String text = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "615.30", "471.15", "24.50")),
						true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		// The tags are why this message goes out through notifyOperationalHtml and not the bare
		// sendMessage, which would deliver them as literal angle brackets.
		assertThat(text).startsWith("<b>💰 Market close — today's realized P/L</b>\n📈");
		assertThat(text).as("no blank line inside the message").doesNotContain("\n\n");
	}

	@Test
	@DisplayName("it claims nothing about the broker session")
	void saysNothingAboutTheSession() {
		// Replaces an assertion that it carried the stamp. No recurring alert this agent pushes
		// does, and a message that mentions no session cannot assert an unchecked one.
		String text = DailyPnlNoticeService
				.compose(reportOf(sale("2026-09-22", "615.30", "471.15", "24.50")),
						true, true, List.of(), PnlReport.Granularity.MONTH)
				.orElseThrow();

		assertThat(text).doesNotContain("SC SESSION").doesNotContain("READ-ONLY");
	}
}
