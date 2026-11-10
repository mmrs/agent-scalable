package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.UpcomingEarnings;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.reports.service.ReportArchiveService;
import capital.scalable.agent.reports.service.ReportRendererService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The brief's earnings dates come from the stored calendar, not from a model's searches.
 *
 * <p>A scheduled run whose research came back empty used to print no dates at all, which on
 * 09.11.2026 replaced an afternoon brief that had them.
 */
@DisplayName("the brief lists upcoming earnings from the stored calendar")
class BriefUpcomingEarningsTest {

	private static final Clock FIXED =
			Clock.fixed(Instant.parse("2026-11-10T12:00:00Z"), ZoneOffset.UTC);

	private static final LocalDate TODAY = LocalDate.of(2026, 11, 10);

	private static Entry entry(String isin, LocalDate date, BigDecimal actual) {
		return new Entry("S" + isin, isin, "Stored " + isin, date, null, actual,
				ReportTime.AFTER_CLOSE, Instant.EPOCH);
	}

	private static PortfolioReport build(List<Entry> stored, ReportFindings.InstrumentFindings found) {
		PortfolioService portfolio = mock(PortfolioService.class);
		when(portfolio.snapshot()).thenReturn(new PortfolioService.Snapshot(SessionMode.READ_ONLY,
				"MONITOR", "EUR",
				List.of(new Verdict("HELD", "Held Co", "H", Action.HOLD, false, BigDecimal.TEN,
						BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ONE,
						new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
						Verdict.Toward.PAST_SELL_LEVEL, null)),
				List.of(new Holding("HELD", "Held Co", "H", BigDecimal.TEN, BigDecimal.TEN,
						BigDecimal.TEN, "EUR")),
				List.of(new WatchItem("WATCH", "Watched Co", "W", BigDecimal.TEN, "EUR", false)),
				List.of(), BigDecimal.TEN, BigDecimal.ONE, 5));
		ReportRendererService renderer = mock(ReportRendererService.class);
		when(renderer.render(any(PortfolioReport.class), anyMap())).thenReturn("<html></html>");
		ReportArchiveService archive = mock(ReportArchiveService.class);
		when(archive.maxNewsPerInstrument()).thenReturn(2);
		when(archive.write(any(), any(LocalDate.class), any())).thenReturn(Path.of("target", "b.html"));
		EarningsCalendarRepository calendar = mock(EarningsCalendarRepository.class);
		when(calendar.inRange(TODAY, TODAY.plusDays(21))).thenReturn(stored);

		ReportTools tools = new ReportTools(portfolio, renderer, archive, FIXED,
				mock(ScClient.class), mock(TradeNormaliserService.class),
				mock(RealizedLedgerService.class));
		tools.setCalendar(calendar, Duration.ofDays(21));
		tools.buildPortfolioReport(found == null ? null
				: List.of(new ReportTools.Research("HELD", null, found.nextEarnings().toString())));

		ArgumentCaptor<PortfolioReport> captured = ArgumentCaptor.forClass(PortfolioReport.class);
		verify(renderer).render(captured.capture(), anyMap());
		return captured.getValue();
	}

	@Test
	@DisplayName("held and watched names are listed with no research at all")
	void listsWithoutResearch() {
		PortfolioReport report = build(List.of(
				entry("WATCH", TODAY.plusDays(3), null),
				entry("HELD", TODAY.plusDays(9), null)), null);

		assertThat(report.researchOmitted()).isTrue();
		assertThat(report.calendarDays()).isEqualTo(21);
		assertThat(report.upcomingEarnings())
				.extracting(UpcomingEarnings::name, UpcomingEarnings::held)
				.containsExactly(org.assertj.core.groups.Tuple.tuple("Watched Co", false),
						org.assertj.core.groups.Tuple.tuple("Held Co", true));
	}

	@Test
	@DisplayName("a reported row, a name no longer followed and a later duplicate are left out")
	void leavesOutWhatIsNotUpcoming() {
		PortfolioReport report = build(List.of(
				entry("HELD", TODAY, new BigDecimal("1.20")),
				entry("GONE", TODAY.plusDays(2), null),
				entry("WATCH", TODAY.plusDays(4), null),
				entry("WATCH", TODAY.plusDays(18), null)), null);

		assertThat(report.upcomingEarnings())
				.extracting(UpcomingEarnings::isin, UpcomingEarnings::date)
				.containsExactly(org.assertj.core.groups.Tuple.tuple("WATCH", TODAY.plusDays(4)));
	}

	@Test
	@DisplayName("a researched date outside the window, or for a name already reported, is dropped")
	void researchStaysInsideTheWindow() {
		ReportFindings.InstrumentFindings late =
				new ReportFindings.InstrumentFindings(List.of(), null, TODAY.plusDays(40));
		ReportFindings.InstrumentFindings today =
				new ReportFindings.InstrumentFindings(List.of(), null, TODAY);

		assertThat(build(List.of(), late).upcomingEarnings()).isEmpty();
		assertThat(build(List.of(entry("HELD", TODAY, new BigDecimal("1.20"))), today)
				.upcomingEarnings()).isEmpty();
	}

	@Test
	@DisplayName("a calendar never swept is said, not shown as a quiet window")
	void anUnsweptCalendarIsNotQuiet() {
		PortfolioReport report = build(List.of(), null);

		assertThat(report.calendarCaveat()).contains("has not been swept");
		assertThat(report.isQuietWindow()).isFalse();
	}

	@Test
	@DisplayName("a window that is not whole days is refused at wiring")
	void refusesAPartialDay() {
		ReportTools tools = new ReportTools(mock(PortfolioService.class),
				mock(ReportRendererService.class), mock(ReportArchiveService.class), FIXED,
				mock(ScClient.class), mock(TradeNormaliserService.class),
				mock(RealizedLedgerService.class));

		org.assertj.core.api.Assertions.assertThatThrownBy(() -> tools.setCalendar(
				mock(EarningsCalendarRepository.class), Duration.ofHours(36)))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	@DisplayName("a researched date fills in only for a holding the calendar has none for")
	void researchFillsTheGap() {
		ReportFindings.InstrumentFindings found =
				new ReportFindings.InstrumentFindings(List.of(), null, TODAY.plusDays(6));

		assertThat(build(List.of(), found).upcomingEarnings())
				.extracting(UpcomingEarnings::date).containsExactly(TODAY.plusDays(6));
		assertThat(build(List.of(entry("HELD", TODAY.plusDays(9), null)), found).upcomingEarnings())
				.extracting(UpcomingEarnings::date).containsExactly(TODAY.plusDays(9));
	}
}
