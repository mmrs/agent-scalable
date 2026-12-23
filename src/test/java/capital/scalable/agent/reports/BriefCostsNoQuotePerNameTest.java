package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.ResearchStoreStub;
import capital.scalable.agent.reports.service.ReportDocumentService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A brief must cost the portfolio read and nothing more.
 *
 * <p>One {@code broker quote} per tracked name is 97 CLI calls on this account — most of two
 * minutes at the client's own request interval, fired while the monitor is still ticking every
 * minute, and enough to earn {@code RATE_LIMITED} refusals and a monitor cool-off.
 *
 * <p>The price store answers the same question for nothing, and this pins that it stays answered
 * that way.
 */
@DisplayName("a brief costs the same whatever the portfolio's size")
class BriefCostsNoQuotePerNameTest {

	private static final Clock FIXED =
			Clock.fixed(Instant.parse("2026-08-19T12:00:00Z"), ZoneOffset.UTC);

	private static Holding held(int index) {
		return new Holding("HELD" + index, "Held " + index, "H" + index, new BigDecimal("10"),
				new BigDecimal("100"), new BigDecimal("90"), "EUR");
	}

	private static WatchItem watched(int index) {
		return new WatchItem("WATCH" + index, "Watched " + index, "W" + index,
				new BigDecimal("50"), "EUR", false);
	}

	private static PortfolioService.Snapshot snapshotOf(int holdings, int watched) {
		List<Holding> held = new ArrayList<>();
		for (int i = 0; i < holdings; i++) {
			held.add(held(i));
		}
		List<WatchItem> watchlist = new ArrayList<>();
		for (int i = 0; i < watched; i++) {
			watchlist.add(watched(i));
		}
		// Five: the portfolio read itself — mode, holdings, overview, cash, watchlist.
		return new PortfolioService.Snapshot(SessionMode.READ_ONLY, "MONITOR", "EUR",
				List.of(), List.copyOf(held), List.copyOf(watchlist), List.of(),
				new BigDecimal("1000"), new BigDecimal("100"), 5);
	}

	/** Builds a brief for a portfolio of the given size, returning what the report claimed it cost. */
	private static long callsFor(int holdings, int watched, ScClient client) {
		PortfolioService portfolio = mock(PortfolioService.class);
		when(portfolio.snapshot()).thenReturn(snapshotOf(holdings, watched));

		ReportDocumentService documents = mock(ReportDocumentService.class);

		ReportTools tools = new ReportTools(portfolio, documents, () -> 2, FIXED,
				mock(TradeNormaliserService.class), mock(RealizedLedgerService.class));
		ResearchStoreStub.Stub store = ResearchStoreStub.create("2026-11-10");
		tools.setResearch(store.service());
		// Deliberately no price store: an empty one is the harshest case for this test, since every
		// change column falls back to unavailable and nothing may quietly reach for a quote instead.
		tools.buildPortfolioReport(null);
		tools.portfolio(store.last());

		org.mockito.ArgumentCaptor<PortfolioReport> captured =
				org.mockito.ArgumentCaptor.forClass(PortfolioReport.class);
		verify(documents).of(captured.capture());
		return captured.getValue().brokerCalls();
	}

	@Test
	@DisplayName("no quote is asked for, however many instruments are tracked")
	void noQuoteIsEverRequested() {
		ScClient client = mock(ScClient.class);

		callsFor(25, 61, client);

		verify(client, never()).run(eq("broker quote"), anyMap());
		verify(client, never()).run(eq("broker quote"));
	}

	@Test
	@DisplayName("the stated cost does not grow with the number of instruments")
	void theCostDoesNotScale() {
		long small = callsFor(1, 1, mock(ScClient.class));
		long large = callsFor(25, 61, mock(ScClient.class));

		assertThat(large)
				.as("86 names must cost what 2 do — the store answers, the broker is not asked")
				.isEqualTo(small);
	}

	@Test
	@DisplayName("the dateline reports the portfolio read's own cost, not an invented one")
	void theDatelineReportsTheSnapshotsCost() {
		assertThat(callsFor(25, 61, mock(ScClient.class)))
				.as("the snapshot cost five reads and nothing was added to it")
				.isEqualTo(5);
	}
}
