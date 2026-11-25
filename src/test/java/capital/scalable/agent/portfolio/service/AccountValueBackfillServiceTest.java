package capital.scalable.agent.portfolio.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.config.ProjectionProperties;
import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.portfolio.entity.AccountValueEntity;
import capital.scalable.agent.portfolio.entity.AccountValueEntity.Source;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.repository.AccountValueRepository;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.reports.service.ReportArchiveService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("account value backfill: the reports' own totals, and a rebuild checked against them")
class AccountValueBackfillServiceTest {

	private static final String DATABASE = "agent_account_value_backfill_test";

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	/** A Wednesday, so the two days before it are weekdays too. */
	private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);

	private static final String ISIN = "US0000000001";

	private static MongoTestSupport.Handle mongo;

	private static AccountValueRepository repository;

	@TempDir
	Path reports;

	private ReportArchiveService archive;

	private PriceHistoryRepository prices;

	private CashFlowService cashFlow;

	private IncomeHistoryRepository income;

	private AccountValueHistoryService history;

	private AccountValueBackfillService backfill;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		repository = mongo.repository(AccountValueRepository.class);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void setUp() {
		mongo.dropDatabase();
		LocalDate monday = TODAY.minusDays(2);
		LocalDate tuesday = TODAY.minusDays(1);

		// Deposit 1000 Monday, buy 10 at 50 Monday; the stored closes are 50 and then 60.
		TradeNormaliserService trades = mock(TradeNormaliserService.class);
		when(trades.cachedForLedger(any())).thenReturn(new TradeNormaliserService.CachedLedger(
				List.of(new Trade(monday, ISIN, "Example", Trade.Kind.BUY, BigDecimal.TEN,
						new BigDecimal("-500"))), Map.of(), 0));
		PriceHistoryRepository prices = mock(PriceHistoryRepository.class);
		this.prices = prices;
		when(prices.between(anyList(), any(), any())).thenReturn(Map.of(ISIN, List.of(
				bar(monday, "50"), bar(tuesday, "60"))));
		CashFlowService cashFlow = mock(CashFlowService.class);
		when(cashFlow.sinceFirst(any())).thenReturn(new CashFlowService.Period(monday, TODAY,
				"EUR", null, null, true, null, List.of(new ObservedCashFlow("tx-1",
						monday.atTime(8, 0), CashFlowKind.DEPOSIT, "SETTLED", "Sent from Revolut",
						"EUR", new BigDecimal("1000"))), 0));
		IncomeHistoryRepository income = mock(IncomeHistoryRepository.class);
		when(income.all()).thenReturn(List.of());
		this.cashFlow = cashFlow;
		this.income = income;
		this.archive = mock(ReportArchiveService.class);
		when(this.archive.list(any())).thenReturn(List.of());

		AccountValueHistoryService history = new AccountValueHistoryService(repository, cashFlow,
				new ProjectionCalculatorService(new ProjectionProperties(List.of(3), List.of(),
						List.of())));
		this.history = history;
		this.backfill = new AccountValueBackfillService(repository, this.archive, trades,
				mock(ScClient.class), prices, cashFlow, income, history, BERLIN,
				Clock.fixed(TODAY.atTime(12, 0).atZone(BERLIN).toInstant(), BERLIN));

		// Today the monitor kept the broker's own cash, which the rebuild walks back from.
		repository.save(new AccountValueEntity(AccountValueEntity.idOf(TODAY.toString(),
				Source.OBSERVED), TODAY.toString(), Source.OBSERVED, "EUR",
				new Decimal128(new BigDecimal("1100")), new Decimal128(new BigDecimal("500")),
				Instant.EPOCH, null));
	}

	private static PriceBar bar(LocalDate day, String close) {
		return new PriceBar(ISIN, day, null, null, null, new BigDecimal(close), "EUR", null, null,
				null, null);
	}

	private Path report(String folder, String name, String html) throws IOException {
		Path path = this.reports.resolve(folder).resolve(name);
		Files.createDirectories(path.getParent());
		Files.writeString(path, html);
		return path;
	}

	@Test
	@DisplayName("each weekday is priced from the trade history and stored closes, cash walked back")
	void rebuildsFromTradesAndCloses() {
		AccountValueBackfillService.Result result = this.backfill.backfill();

		assertThat(result.reconstructedDays()).isEqualTo(2);
		AccountValueEntity tuesday = repository.findById(AccountValueEntity.idOf(
				TODAY.minusDays(1).toString(), Source.RECONSTRUCTED)).orElseThrow();
		assertThat(tuesday.total().bigDecimalValue()).isEqualByComparingTo("1100");   // 10 × 60 + 500
		assertThat(tuesday.cash().bigDecimalValue()).isEqualByComparingTo("500");
		assertThat(repository.findById(AccountValueEntity.idOf(TODAY.toString(), Source.OBSERVED))
				.orElseThrow().total().bigDecimalValue())
				.as("a kept day is never touched").isEqualByComparingTo("1100");
	}

	@Test
	@DisplayName("a report's own total is stored apart and measured against the rebuild")
	void readsReportsAndCompares() throws IOException {
		LocalDate monday = TODAY.minusDays(2);
		Path brief = report("Portfolio Brief", "20261123 - Portfolio Brief.html",
				"<!-- a viewer that strips <script> renders this -->"
						+ "<p>generated 16:30 · 4 CLI calls</p><div>Total value</div><div>€1,020.00</div>"
						+ "<div>Cash</div><div>€500.00</div><script>var x = 1;</script>");
		Path projection = report("Projection", "20261123 - Projection.html",
				"<p>generated 23:15 · 3 CLI calls</p><div>Broker total</div><div>€1,010.00</div>"
						+ "<div>of which cash €500.00</div>");
		when(this.archive.list(ReportArchiveService.Kind.PORTFOLIO)).thenReturn(
				List.of(new ReportArchiveService.Stored(brief, Instant.EPOCH)));
		when(this.archive.list(ReportArchiveService.Kind.PROJECTION)).thenReturn(
				List.of(new ReportArchiveService.Stored(projection, Instant.EPOCH)));

		AccountValueBackfillService.Result result = this.backfill.backfill();

		AccountValueEntity reported = repository.findById(AccountValueEntity.idOf(
				monday.toString(), Source.REPORT)).orElseThrow();
		assertThat(reported.total().bigDecimalValue()).as("the later report of the day wins")
				.isEqualByComparingTo("1010");
		assertThat(reported.note()).isEqualTo("20261123 - Projection.html");
		assertThat(result.problems()).as("a comment naming a script tag hides nothing")
				.noneMatch(problem -> problem.contains("no total found"));
		assertThat(result.comparison().days()).isEqualTo(1);
		assertThat(result.comparison().maxAbsGap()).isEqualByComparingTo("10");   // 10 × 50 + 500
	}

	@Test
	@DisplayName("trades the rebuild cannot use are named, never silently dropped")
	void namesWhatTheRebuildLeavesOut() {
		LocalDate monday = TODAY.minusDays(2);
		TradeNormaliserService trades = mock(TradeNormaliserService.class);
		when(trades.cachedForLedger(any())).thenReturn(new TradeNormaliserService.CachedLedger(
				List.of(new Trade(monday, ISIN, "Example", Trade.Kind.BUY, BigDecimal.TEN,
						new BigDecimal("-500")),
						new Trade(monday, ISIN, "Example", Trade.Kind.BUY, null, null)), Map.of(), 2));
		AccountValueBackfillService partial = new AccountValueBackfillService(repository,
				this.archive, trades, mock(ScClient.class), this.prices, this.cashFlow,
				this.income, this.history, BERLIN,
				Clock.fixed(TODAY.atTime(12, 0).atZone(BERLIN).toInstant(), BERLIN));

		AccountValueBackfillService.Result result = partial.backfill();

		assertThat(result.reconstructedDays()).isEqualTo(2);
		assertThat(result.problems())
				.anyMatch(problem -> problem.startsWith("2 trade(s) in another currency"))
				.anyMatch(problem -> problem.startsWith("1 trade(s) without"));
	}

	@Test
	@DisplayName("a figure is read only where it is a plain amount, never guessed")
	void readsMoneyStrictly() {
		assertThat(AccountValueBackfillService.money("−€10,843.75")).isEqualByComparingTo("-10843.75");
		assertThat(AccountValueBackfillService.money("€83,402.82")).isEqualByComparingTo("83402.82");
		assertThat(AccountValueBackfillService.money("Not stated")).isNull();
	}
}
