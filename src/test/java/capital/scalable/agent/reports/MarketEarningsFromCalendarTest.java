package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Refresh;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.MarketReport;
import capital.scalable.agent.reports.model.UpcomingEarnings;
import capital.scalable.agent.reports.ResearchStoreStub;
import capital.scalable.agent.reports.service.ReportDocumentService;

import static org.mockito.Mockito.never;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The market brief's earnings come from the stored calendar, not from the model copying them across.
 */
@DisplayName("the market brief lists upcoming earnings from the stored calendar")
class MarketEarningsFromCalendarTest {

	private static final Clock FIXED =
			Clock.fixed(Instant.parse("2026-11-10T12:00:00Z"), ZoneOffset.UTC);

	private static final LocalDate TODAY = LocalDate.of(2026, 11, 10);

	private static Entry entry(String symbol, LocalDate date, BigDecimal actual) {
		return new Entry(symbol, "ISIN" + symbol, "Name " + symbol, date, null, actual,
				ReportTime.BEFORE_OPEN, Instant.EPOCH);
	}

	private static MarketReport build(Optional<Refresh> refresh, List<Entry> stored,
			PortfolioService portfolio) {
		ReportDocumentService documents = mock(ReportDocumentService.class);
		EarningsCalendarRepository calendar = mock(EarningsCalendarRepository.class);
		when(calendar.readRefresh()).thenReturn(refresh);
		when(calendar.inRange(TODAY, TODAY.plusDays(21))).thenReturn(stored);

		ReportTools tools = new ReportTools(portfolio, documents, () -> 2, FIXED,
				mock(TradeNormaliserService.class), mock(RealizedLedgerService.class));
		ResearchStoreStub.Stub store = ResearchStoreStub.create("2026-11-10");
		tools.setResearch(store.service());
		tools.setCalendar(calendar, Duration.ofDays(21));
		when(portfolio.stamp()).thenReturn(new PortfolioService.Stamp(
				capital.scalable.agent.broker.model.SessionMode.READ_ONLY, "MONITOR", "EUR"));
		tools.buildMarketReport(List.of(), List.of(), List.of(), List.of(), "tone", null);
		tools.market(store.last());

		ArgumentCaptor<MarketReport> captured = ArgumentCaptor.forClass(MarketReport.class);
		verify(documents).of(captured.capture());
		return captured.getValue();
	}

	@Test
	@DisplayName("followed names only, held ones tagged, reported ones dropped — and no broker read")
	void followedOnlyWithNoBrokerRead() {
		Refresh refresh = new Refresh(Instant.EPOCH, 3, 0, List.of(), List.of("HLD", "WCH"),
				TODAY.plusDays(300), List.of(), List.of("HLD"), List.of());
		PortfolioService portfolio = mock(PortfolioService.class);

		MarketReport report = build(Optional.of(refresh), List.of(
				entry("WCH", TODAY.plusDays(4), null),
				entry("HLD", TODAY.plusDays(2), null),
				entry("GONE", TODAY.plusDays(1), null),
				entry("WCH", TODAY, new BigDecimal("0.50"))), portfolio);

		assertThat(report.upcomingEarnings())
				.extracting(UpcomingEarnings::name, UpcomingEarnings::held,
						UpcomingEarnings::timeLabel)
				.containsExactly(tuple("Name HLD", true, "before open"),
						tuple("Name WCH", false, "before open"));
		assertThat(report.earningsDays()).isEqualTo(21);
		assertThat(report.earningsCaveat()).isNull();
		verify(portfolio, never()).snapshot();
	}

	@Test
	@DisplayName("a calendar never swept is said, not shown as a quiet window")
	void unsweptIsNotQuiet() {
		MarketReport report = build(Optional.empty(), List.of(), mock(PortfolioService.class));

		assertThat(report.isQuietEarnings()).isFalse();
		assertThat(report.earningsCaveat()).contains("has not been swept");
	}

	@Test
	@DisplayName("stored dates alone do not make a brief with no research look researched")
	void calendarIsNotResearch() {
		MarketReport report = new MarketReport(TODAY, null, null, List.of(), List.of(), List.of(),
				List.of(), null,
				List.of(new UpcomingEarnings("ISIN", "Name", TODAY.plusDays(2), ReportTime.UNKNOWN,
						true)), 21, null);

		assertThat(report.isEmpty()).isTrue();
	}

	@Test
	@DisplayName("an older brief still lists a report that has come out since its day")
	void olderBriefKeepsWhatWasStillToCome() {
		Refresh refresh = new Refresh(Instant.EPOCH, 1, 0, List.of(), List.of("HLD"),
				TODAY.plusDays(300), List.of(), List.of("HLD"), List.of());

		assertThat(build(Optional.of(refresh), List.of(entry("HLD", TODAY.plusDays(2), new BigDecimal("0.5"))),
				mock(PortfolioService.class)).upcomingEarnings())
				.extracting(UpcomingEarnings::name).containsExactly("Name HLD");
	}
}
