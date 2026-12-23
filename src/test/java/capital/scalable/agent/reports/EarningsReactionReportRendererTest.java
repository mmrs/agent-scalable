package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.reports.model.EarningsReactionReport;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.ReportDocument.Column;
import capital.scalable.agent.reports.model.ReportDocument.Row;
import capital.scalable.agent.reports.model.ReportDocument.Table;
import capital.scalable.agent.reports.model.EarningsReactionReport.Coverage;
import capital.scalable.agent.reports.model.EarningsReactionReport.EpsCheck;
import capital.scalable.agent.reports.model.EarningsReactionReport.Event;
import capital.scalable.agent.reports.model.EarningsReactionReport.InstrumentHistory;
import capital.scalable.agent.reports.model.EarningsReactionReport.State;
import capital.scalable.agent.reports.model.EarningsReactionReport.Tag;
import capital.scalable.agent.reports.model.EarningsReactionReport.Window;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The earnings reaction page as the reader gets it, asserted on the document. */
class EarningsReactionReportRendererTest extends BaseIT {

	private static final LocalDate TODAY = LocalDate.of(2026, 10, 23);

	private static final List<Integer> WINDOWS = List.of(1, 5, 10, 20, 30, 90);

	@Autowired
	private ReportDocumentService documents;

	private static Window measured(int days, String percent) {
		return new Window(days, TODAY, State.MEASURED, new BigDecimal(percent));
	}

	private static Window state(int days, State state) {
		return new Window(days, TODAY.plusDays(days), state, null);
	}

	private static Event active() {
		return new Event("US1", "ASML Holding", "ASML.AS", Tag.HELD, LocalDate.of(2026, 10, 20),
				ReportTime.AFTER_CLOSE, LocalDate.of(2026, 10, 19), new BigDecimal("600"),
				LocalDate.of(2026, 10, 21), 2, new BigDecimal("11.0415"), new BigDecimal("12.93"),
				EpsCheck.CONSISTENT, List.of(measured(1, "5.04"), state(5, State.NOT_YET), state(10, State.NOT_YET),
						state(20, State.NOT_YET), state(30, State.NOT_YET), state(90, State.NOT_YET)),
				LocalDate.of(2027, 1, 27));
	}

	private static Event completed() {
		return new Event("US2", "Taiwan Semiconductor", "2330.TW", Tag.NOT_FOLLOWED,
				LocalDate.of(2026, 8, 3), ReportTime.UNKNOWN, LocalDate.of(2026, 7, 31),
				new BigDecimal("100"), LocalDate.of(2026, 8, 4), 2, new BigDecimal("29.241"),
				new BigDecimal("148.94339999999997"), EpsCheck.NOT_COMPARABLE,
				List.of(measured(1, "-2.0"), measured(5, "0"), state(10, State.SUSPECTED_SPLIT),
						state(20, State.NO_END_BAR), state(30, State.NO_BASE_BAR),
						state(90, State.NOT_YET)),
				null);
	}

	private EarningsReactionReport report(SessionMode mode, List<Event> active,
			List<InstrumentHistory> history, LocalDateTime tagsAsOf) {
		return new EarningsReactionReport(TODAY, LocalTime.of(23, 5), mode, "MONITOR", WINDOWS, 30,
				active, history, new Coverage(1, 0, 1, 1, 1, 1, 1), tagsAsOf,
				LocalDate.of(2026, 8, 12));
	}

	private String full() {
		return ReportText.of(document());
	}

	private ReportDocument document() {
		return this.documents.of(report(SessionMode.READ_ONLY, List.of(active()),
				List.of(new InstrumentHistory("US2", "Taiwan Semiconductor", "2330.TW",
						Tag.NOT_FOLLOWED, null, List.of(completed()))),
				LocalDateTime.of(2026, 10, 23, 9, 1)));
	}

	@Test
	@DisplayName("the page carries no mode badges: the console shows the session")
	void stampsModes() {
		String text = ReportText.of(this.documents.of(report(SessionMode.UNKNOWN, List.of(), List.of(), null)));

		assertThat(text).doesNotContain("SC SESSION").doesNotContain("AGENT MONITOR");
	}

	@Test
	@DisplayName("the record's start, the tags' age and the raw-change note are stated")
	void statesItsLimits() {
		assertThat(full()).contains("The earnings record begins on 12.08.2026")
				.contains("Held and watched as of the calendar sweep at 23.10.2026 09:01.")
				.contains("no adjustment for the market or for currency");
	}

	@Test
	@DisplayName("without a recorded split the tags are said to be unknown")
	void tagsUnknown() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, List.of(active()),
				List.of(), null)));

		assertThat(text).contains("Held and watched are not known yet");
	}

	@Test
	@DisplayName("every window state reads as itself, and none is blank")
	void everyStateLabelled() {
		String text = full();

		assertThat(text).contains("+5.0%").contains("-2.0%").contains("+0.0%")
				.contains("not yet").contains("suspected split in this window")
				.contains("no bar on the window's last day").contains("no bar at the base close");
		assertThat(ReportText.table(document(), "Reported").rows().getFirst().cells())
				.allMatch(cell -> !cell.text().isBlank());
	}

	@Test
	@DisplayName("timing, the two-session span and an EPS mismatch are marked on the row")
	void rowMarkers() {
		assertThat(full()).contains("after close").contains("timing unknown")
				.contains("1 day spans 2 sessions").contains("not comparable")
				.contains("148.9434").contains("held").contains("no longer followed")
				.contains("reports with too few earlier quarters held to check against\n1");
	}

	@Test
	@DisplayName("a report with no actual says its date is unconfirmed")
	void missingActualIsUnconfirmed() {
		// Only a published figure says a report happened; a dated row alone is a schedule, and one
		// the provider may since have moved.
		Event pending = new Event("US3", "BP PLC", "BP", Tag.WATCHED, LocalDate.of(2026, 10, 13),
				ReportTime.UNKNOWN, LocalDate.of(2026, 10, 12), new BigDecimal("30"),
				LocalDate.of(2026, 10, 14), 2, new BigDecimal("0.4236"), null, EpsCheck.NOT_CHECKED,
				List.of(measured(1, "4.2"), state(5, State.NOT_YET), state(10, State.NOT_YET),
						state(20, State.NOT_YET), state(30, State.NOT_YET), state(90, State.NOT_YET)),
				LocalDate.of(2026, 10, 30));

		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, List.of(pending), List.of(),
				null)))).contains("not published · date unconfirmed");
		assertThat(full()).doesNotContain("not published");
	}

	@Test
	@DisplayName("nothing on the page averages, ranks or explains a reaction")
	void claimsNothing() {
		String text = full().toLowerCase(Locale.ROOT);

		assertThat(text).doesNotContain("average").doesNotContain("usually")
				.doesNotContain("tends to").doesNotContain("because").doesNotContain("forecast")
				.doesNotContain("best").doesNotContain("worst");
	}

	@Test
	@DisplayName("an empty record says there is nothing to measure")
	void emptyRecord() {
		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, List.of(), List.of(), null))))
				.contains("No report has passed yet");
	}

	@Test
	@DisplayName("the next report date sits beside the status, and the 90-day column is explained")
	void nextDateAndNinety() {
		assertThat(full()).contains("· next 27.01.2027").contains("no next date held")
				.contains("90 days")
				.contains("The 90-day column is longer than a quarter, so it can span the next "
						+ "report as well.")
				.contains("Reports whose 30-day window has not closed yet");
	}

	@Test
	@DisplayName("Active stops at its 30-day limit, and the 90-day column is History's alone")
	void ninetyOnlyInHistory() {
		Table active = ReportText.table(document(), "Instrument");
		Table history = ReportText.table(document(), "Reported");

		assertThat(active.columns()).extracting(Column::label).contains("30 days").doesNotContain("90 days")
				.hasSize(4 + 5);
		assertThat(history.columns()).extracting(Column::label).contains("90 days");
	}

	@Test
	@DisplayName("a row and a folded history name their instrument, for its logo")
	void logos() {
		assertThat(ReportText.table(document(), "Instrument").rows()).extracting(Row::isin).containsExactly("US1");
		assertThat(ReportText.table(document(), "Reported").isin()).isEqualTo("US2");
	}

	@Test
	@DisplayName("renders the same twice")
	void deterministic() {
		assertThat(full()).isEqualTo(full());
	}
}
