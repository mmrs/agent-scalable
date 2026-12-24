package capital.scalable.agent.broker.repository;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.engine.model.Trade;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The trade cache against a real database, where identity and order are decided.
 *
 * <p>A double holding objects in a map covers neither: a shared document id and an unstable sort
 * are faults only the store can have, and both cost sales — silently dropped from the ledger, or
 * reported unmatched.
 */
@DisplayName("the trade history cache in MongoDB")
class MongoTradeHistoryRepositoryTest {

	private static final String DATABASE = "agent_trade_history_test";

	private static final Instant WRITTEN = Instant.parse("2026-08-13T20:00:00Z");

	private static final String DAY = "2026-08-11";

	private static final LocalDateTime CUTOFF = LocalDateTime.parse("2026-08-12T00:00:00");

	private static MongoTestSupport.Handle mongo;

	private static MongoTradeHistoryRepository history;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		history = new MongoTradeHistoryRepository(
				mongo.repository(TradeHistoryDocumentRepository.class),
				mongo.repository(ReconciliationStampDocumentRepository.class),
				mongo.template());
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}

	private static ObservedTrade observed(String txId, String day, String time, String isin,
			String amount) {
		return new ObservedTrade(
				new Trade(LocalDate.parse(day), isin, isin, Trade.Kind.BUY, BigDecimal.ONE,
						new BigDecimal(amount)),
				LocalDateTime.parse(day + "T" + time), txId, "settled", false);
	}

	@Test
	@DisplayName("two trades alike in every field but the broker's id are both kept")
	void alikeTransactionsAreBothKept() {
		// One order filled in two parts, or a position bought in equal tranches. Only the broker's
		// id tells them apart; anything derived from the rest loses a purchase, and the sale it
		// should have paired with then reports unmatched.
		history.cache(List.of(
				observed("tx-1", DAY, "10:00:00", "US1", "1000"),
				observed("tx-2", DAY, "10:00:00", "US1", "1000")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF)).hasSize(2);
	}

	@Test
	@DisplayName("re-writing the same transaction replaces it rather than adding a second")
	void reWritingATransactionReplacesIt() {
		// The other half: the window is re-fetched on every sync tick, so without id-keyed writes
		// each one would add another copy and inflate the realized total.
		List<ObservedTrade> same = List.of(observed("tx-1", DAY, "10:00:00", "US1", "1000"));

		history.cache(same, WRITTEN);
		history.cache(same, WRITTEN);

		assertThat(history.cachedBefore(CUTOFF)).hasSize(1);
		assertThat(mongo.template().getCollection(CachedTransaction.COLLECTION).countDocuments())
				.isEqualTo(1);
	}

	@Test
	@DisplayName("a ledger read ignores the income and cash rows sharing its collection")
	void ledgerReadsIgnoreOtherKinds() {
		// The merge put three kinds in one collection. Nothing the FIFO ledger reads may see the
		// other two: a deposit folded into a sale's matching produces a plausible total, not an
		// error, which is the failure the golden-copy diff exists to catch at the other end.
		history.cache(List.of(observed("tx-1", DAY, "10:00:00", "US1", "1000")), WRITTEN);
		insertForeignKinds();

		assertThat(history.cachedBefore(CUTOFF))
				.extracting(ObservedTrade::txId)
				.containsExactly("tx-1");
		assertThat(history.isEmpty()).isFalse();
		assertThat(mongo.template().getCollection(CachedTransaction.COLLECTION).countDocuments())
				.as("the other kinds are still there — they were skipped, not deleted")
				.isEqualTo(3);
	}

	@Test
	@DisplayName("emptiness is counted by type, so other kinds do not hide an empty trade cache")
	void emptinessIsCountedByType() {
		// An unfiltered count() answered this before the merge. After it, a store holding only
		// dividends would report the trade cache as populated, and the cold rebuild never runs.
		insertForeignKinds();

		assertThat(history.isEmpty()).isTrue();
	}

	/** One income row and one cash row, written straight in as the other domains write them. */
	private void insertForeignKinds() {
		mongo.template().getCollection(CachedTransaction.COLLECTION).insertMany(List.of(
				new org.bson.Document("_id", "tx-div")
						.append("type", "CASH").append("kind", "DISTRIBUTION")
						.append("status", "settled").append("name", "a dividend")
						.append("currency", "EUR")
						.append("amount", new org.bson.types.Decimal128(new BigDecimal("12.07")))
						.append("occurredAt", Date.from(
								LocalDateTime.parse(DAY + "T00:00:00").toInstant(ZoneOffset.UTC))),
				new org.bson.Document("_id", "tx-in")
						.append("type", "CASH").append("kind", "DEPOSIT")
						.append("status", "settled").append("name", "Sent from Revolut")
						.append("currency", "EUR")
						.append("amount", new org.bson.types.Decimal128(new BigDecimal("1000")))
						.append("occurredAt", Date.from(
								LocalDateTime.parse(DAY + "T00:00:00").toInstant(ZoneOffset.UTC)))));
	}

	@Test
	@DisplayName("order comes back by the broker's own clock, not by insertion")
	void orderFollowsTheTimestamp() {
		// FIFO pairs a sale against the oldest open buy, so a same-day pair restored the wrong way
		// round reports the sale unmatched. Written newest-first to prove the sort is doing it.
		history.cache(List.of(
				observed("tx-late", DAY, "15:30:00", "CCC", "300"),
				observed("tx-early", DAY, "09:05:00", "AAA", "100"),
				observed("tx-mid", DAY, "11:45:00", "BBB", "200")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF))
				.extracting(row -> row.trade().isin())
				.containsExactly("AAA", "BBB", "CCC");
	}

	@Test
	@DisplayName("the cut is exclusive, so the live window is never served from the cache")
	void theCutIsExclusive() {
		// A trade exactly at midnight belongs to the broker's side. Serving it from here too is how
		// one trade would be counted twice.
		history.cache(List.of(
				observed("tx-before", DAY, "23:59:59", "AAA", "100"),
				observed("tx-at", "2026-08-12", "00:00:00", "BBB", "200")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF))
				.extracting(row -> row.trade().isin()).containsExactly("AAA");
	}

	@Test
	@DisplayName("all() carries no cutoff, unlike cachedBefore — the live window included")
	void allIgnoresTheCutoff() {
		// What a report reads now that a sync, not the report, does the fetching: everything the
		// sync has ever written, live window included, ordered the same way cachedBefore is.
		history.cache(List.of(
				observed("tx-after", "2026-08-12", "00:00:00", "BBB", "200"),
				observed("tx-before", DAY, "23:59:59", "AAA", "100")), WRITTEN);

		assertThat(history.all())
				.extracting(row -> row.trade().isin()).containsExactly("AAA", "BBB");
	}

	@Test
	@DisplayName("the broker's status, cancellation and timestamp survive")
	void brokerFieldsRoundTrip() {
		// Stored so a cached row says why it was kept, rather than only that it was.
		history.cache(List.of(observed("tx-1", DAY, "10:00:00", "US1", "1000")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF)).singleElement().satisfies(row -> {
			assertThat(row.status()).isEqualTo("settled");
			assertThat(row.cancelled()).isFalse();
			assertThat(row.txId()).isEqualTo("tx-1");
			assertThat(row.at()).isEqualTo(LocalDateTime.parse(DAY + "T10:00:00"));
			assertThat(row.trade().when()).as("the date is the timestamp's, never a second copy")
					.isEqualTo(LocalDate.parse(DAY));
		});
	}

	@Test
	@DisplayName("amounts survive the Decimal128 round trip unrounded")
	void decimalsRoundTrip() {
		history.cache(List.of(observed("tx-1", DAY, "10:00:00", "US1", "1452.025")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF)).singleElement()
				.extracting(row -> row.trade().amount())
				.isEqualTo(new BigDecimal("1452.025"));
	}

	@Test
	@DisplayName("an empty collection reports empty, which forces a full page-through")
	void emptyIsReported() {
		assertThat(history.isEmpty()).isTrue();

		history.cache(List.of(observed("tx-1", DAY, "10:00:00", "US1", "100")), WRITTEN);

		assertThat(history.isEmpty()).isFalse();
	}

	/** The broker confirming every candidate is retracted — the pre-verification behaviour. */
	private static final TradeHistoryRepository.RetractionCheck GONE = txId -> true;

	/** The broker confirming nothing is gone, which must leave every candidate in place. */
	private static final TradeHistoryRepository.RetractionCheck STILL_THERE = txId -> false;

	/** A sale for the enrichment scenarios; the base helper deals in buys. */
	private static ObservedTrade sale(String txId, String day) {
		return new ObservedTrade(
				new Trade(LocalDate.parse(day), "US0000000001", "Some Corp", Trade.Kind.SELL,
						BigDecimal.ONE, new BigDecimal("100")),
				LocalDateTime.parse(day + "T10:00:00"), txId, "SETTLED", false);
	}

	private static TradeHistoryRepository.TaxBreakdown breakdown() {
		return new TradeHistoryRepository.TaxBreakdown(new BigDecimal("19.51"),
				new BigDecimal("18.50"), new BigDecimal("1.01"), null, null, WRITTEN);
	}

	@Test
	@DisplayName("enrichment round-trips, and a warm re-observation cannot erase it")
	void enrichmentSurvivesReObservation() {
		history.cache(List.of(sale("tx-s1", DAY)), WRITTEN);
		history.enrich("tx-s1", breakdown());
		assertThat(history.unenrichedSettledSales(10)).as("enriched leaves the work list").isEmpty();

		// The warm tick re-writes the live window from the feed, which carries no tax.
		history.cache(List.of(sale("tx-s1", DAY)), WRITTEN.plusSeconds(600));

		assertThat(history.unenrichedSettledSales(10))
				.as("re-observation must not un-enrich the sale")
				.isEmpty();
	}

	@Test
	@DisplayName("a trade missing from the window but still at the broker is kept, not deleted")
	void aRestatedTradeIsNotDeleted() {
		// The window is judged on the STORED timestamp, so a trade the broker restates to before
		// the cutoff sits in the prior slice and is absent from the fresh fetch — which alone is
		// indistinguishable from a retraction.
		//
		// Deleting it loses it for good: it now sits before the window, and no pass fetches it.
		history.cache(List.of(sale("tx-restated", DAY), sale("tx-live", DAY)), WRITTEN);

		history.replaceWindow(LocalDateTime.parse("2026-08-01T00:00:00"),
				List.of(sale("tx-live", DAY)), WRITTEN.plusSeconds(60), STILL_THERE);

		assertThat(history.all()).extracting(ObservedTrade::txId)
				.as("the broker says it exists, so absence from one window proves nothing")
				.containsExactlyInAnyOrder("tx-restated", "tx-live");
	}

	@Test
	@DisplayName("a trade the broker confirms is gone is removed")
	void aConfirmedRetractionIsDeleted() {
		// The other half: confirmation is what a delete now rests on, so it must still happen.
		history.cache(List.of(sale("tx-retracted", DAY), sale("tx-live", DAY)), WRITTEN);

		history.replaceWindow(LocalDateTime.parse("2026-08-01T00:00:00"),
				List.of(sale("tx-live", DAY)), WRITTEN.plusSeconds(60), GONE);

		assertThat(history.all()).extracting(ObservedTrade::txId).containsExactly("tx-live");
	}

	@Test
	@DisplayName("the work list is settled sales only, oldest first, capped at the limit")
	void workListIsSettledSalesOldestFirst() {
		history.cache(List.of(
				observed("tx-buy", DAY, "09:00:00", "US1", "-50"),      // a buy carries no tax
				sale("tx-new", "2026-08-12"),
				sale("tx-old", "2026-08-10"),
				sale("tx-mid", DAY)), WRITTEN);
		// A filled sale is not settled yet: its figures can still be restated.
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse(DAY), "US2", "US2", Trade.Kind.SELL, BigDecimal.ONE,
						new BigDecimal("70")),
				LocalDateTime.parse(DAY + "T11:00:00"), "tx-filled", "FILLED", false)), WRITTEN);

		assertThat(history.unenrichedSettledSales(2))
				.as("settled sales only, oldest first, no more than asked for")
				.containsExactly("tx-old", "tx-mid");

		// Any terminal spelling the normaliser admits must enter the work list — EXECUTED once
		// slipped through a SETTLED-only filter and stayed gross-only forever.
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-09"), "US3", "US3", Trade.Kind.SELL,
						BigDecimal.ONE, new BigDecimal("80")),
				LocalDateTime.parse("2026-08-09T10:00:00"), "tx-exec", "EXECUTED", false)), WRITTEN);
		assertThat(history.unenrichedSettledSales(1)).containsExactly("tx-exec");
	}

	@Test
	@DisplayName("a price is kept through a re-read, and leaves the sale still owing its tax")
	void priceSurvivesTheNextSync() {
		history.cache(List.of(sale("tx-old", "2026-08-10"), sale("tx-new", DAY)), WRITTEN);
		assertThat(history.unpriced(10)).as("newest first").containsExactly("tx-new", "tx-old");

		history.price("tx-new", new BigDecimal("137.9505"), new BigDecimal("0.99"));
		history.cache(List.of(sale("tx-new", DAY)), WRITTEN.plusSeconds(60));

		assertThat(history.unpriced(10)).containsExactly("tx-old");
		assertThat(history.unenrichedSettledSales(10)).containsExactly("tx-old", "tx-new");
	}

	@Test
	@DisplayName("a quantity-only restatement also invalidates stored enrichment")
	void quantityRestatementInvalidatesEnrichment() {
		history.cache(List.of(sale("tx-qty", DAY)), WRITTEN);
		history.enrich("tx-qty", breakdown());

		// Same amount, different quantity: the stored tax describes a different trade.
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse(DAY), "US0000000001", "Some Corp", Trade.Kind.SELL,
						new BigDecimal("2"), new BigDecimal("100")),
				LocalDateTime.parse(DAY + "T10:00:00"), "tx-qty", "SETTLED", false)),
				WRITTEN.plusSeconds(60));

		assertThat(history.unenrichedSettledSales(10)).containsExactly("tx-qty");
	}

	@Test
	@DisplayName("a window replace keeps enrichment for re-observed trades, and never touches older ones")
	void replaceWindowKeepsEnrichmentAndOlderSlice() {
		history.cache(List.of(sale("tx-ancient", "2026-06-01"), sale("tx-live", DAY)), WRITTEN);
		history.enrich("tx-ancient", breakdown());
		history.enrich("tx-live", breakdown());

		// The deep pass re-lists tx-live and no longer lists anything else in the window.
		history.replaceWindow(LocalDateTime.parse("2026-08-01T00:00:00"),
				List.of(sale("tx-live", DAY)), WRITTEN.plusSeconds(60), GONE);

		assertThat(history.unenrichedSettledSales(10))
				.as("neither the replaced trade nor the untouched older one lost its enrichment")
				.isEmpty();
		assertThat(history.all()).extracting(ObservedTrade::txId)
				.containsExactly("tx-ancient", "tx-live");
	}

	@Test
	@DisplayName("the tax join serves enriched sales, asked-and-none as zero, and skips the rest")
	void taxJoinServesEnrichedSales() {
		// The projection behind this read fetches two fields of a document whose entity has a
		// primitive, and a partial mapping crash here takes report_pnl down with it.
		history.cache(List.of(sale("tx-taxed", DAY), sale("tx-raw", DAY),
				sale("tx-none", "2026-08-10")), WRITTEN);
		history.enrich("tx-taxed", breakdown());
		history.enrich("tx-none", new TradeHistoryRepository.TaxBreakdown(
				null, null, null, null, null, WRITTEN));

		assertThat(history.taxByTransaction())
				.containsOnlyKeys("tx-taxed", "tx-none")
				.containsEntry("tx-taxed", new BigDecimal("19.51"))
				.containsEntry("tx-none", BigDecimal.ZERO);
	}

	@Test
	@DisplayName("the reconciliation stamp round-trips and is absent on a fresh database")
	void reconciliationStampRoundTrips() {
		assertThat(history.lastReconciled()).as("a fresh database has never reconciled").isEmpty();

		history.stampReconciled(WRITTEN);

		assertThat(history.lastReconciled()).contains(WRITTEN);
	}

	@Test
	@DisplayName("a restated amount invalidates stored enrichment, re-queueing the sale")
	void restatedAmountInvalidatesEnrichment() {
		history.cache(List.of(sale("tx-rst", DAY)), WRITTEN);
		history.enrich("tx-rst", breakdown());
		assertThat(history.unenrichedSettledSales(10)).isEmpty();

		// The broker restates the proceeds: same trade id, different amount.
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse(DAY), "US0000000001", "Some Corp", Trade.Kind.SELL,
						BigDecimal.ONE, new BigDecimal("95")),
				LocalDateTime.parse(DAY + "T10:00:00"), "tx-rst", "SETTLED", false)), WRITTEN.plusSeconds(60));

		assertThat(history.unenrichedSettledSales(10))
				.as("the old tax no longer describes this trade; a fresh fetch is owed")
				.containsExactly("tx-rst");
	}

	@Test
	@DisplayName("the work list matches every terminal spelling the normaliser admits")
	void workListCoversEveryAdmittedSpelling() {
		// The two lists are separate constants; this is what fails the build when they drift.
		assertThat(TradeHistoryRepository.TERMINAL_SALE_STATUSES)
				.as("a spelling the cache admits but the work list misses is enriched never")
				.containsExactlyInAnyOrderElementsOf(TradeNormaliserService.completedStatuses().stream()
						.filter(status -> !"filled".equals(status)).toList());
	}

	@Test
	@DisplayName("a mixed-case status still enters the work list")
	void mixedCaseStatusIsFound() {
		history.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse(DAY), "US0000000001", "Some Corp", Trade.Kind.SELL,
						BigDecimal.ONE, new BigDecimal("100")),
				LocalDateTime.parse(DAY + "T10:00:00"), "tx-mixed", "Settled", false)), WRITTEN);

		assertThat(history.unenrichedSettledSales(10)).containsExactly("tx-mixed");
	}

	@Test
	@DisplayName("a window replace that would retract most of the cache is refused")
	void massRetractionIsRefused() {
		history.cache(List.of(sale("tx-a", DAY), sale("tx-b", DAY), sale("tx-c", DAY),
				sale("tx-d", DAY)), WRITTEN);

		// A truncated fetch: one trade back where four are cached.
		history.replaceWindow(LocalDateTime.parse("2026-08-01T00:00:00"),
				List.of(sale("tx-a", DAY)), WRITTEN.plusSeconds(60), GONE);

		assertThat(history.all()).extracting(ObservedTrade::txId)
				.as("a lost page must not read as three retractions")
				.containsExactlyInAnyOrder("tx-a", "tx-b", "tx-c", "tx-d");
	}

}
