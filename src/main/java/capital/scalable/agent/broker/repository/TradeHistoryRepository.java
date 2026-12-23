package capital.scalable.agent.broker.repository;

import java.util.Set;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import capital.scalable.agent.broker.model.ObservedTrade;

/**
 * Settled trade history, so the ledger stops re-reading four years of it.
 *
 * <p>A port rather than the document repository itself, for the reason
 * {@code InstrumentRepository} gives: the engine stays testable without one, and
 * {@code MongoRepository} is a twenty-method interface no hand-written double can implement.
 *
 * <p>The unit is an instant, not a day. The broker's own filter takes a timestamp, so a date-shaped
 * boundary only added a second way to say the same thing.
 */
public interface TradeHistoryRepository {

	/**
	 * The terminal spellings a sale settles under — the normaliser's {@code COMPLETED} list
	 * minus {@code filled}, an execution whose figures settlement can still restate.
	 *
	 * <p>Kept in step with that list: a work-list narrower than what enters the cache
	 * leaves sales counted in gross P&amp;L yet never enriched.
	 */
	List<String> TERMINAL_SALE_STATUSES = List.of("settled", "executed", "completed", "done");

	/** True when nothing is cached, which is the one case that must page the whole history. */
	boolean isEmpty();

	/** Every cached trade executed before {@code cutoff}, in the order the ledger pairs them. */
	List<ObservedTrade> cachedBefore(LocalDateTime cutoff);

	/**
	 * Every cached trade, with no cutoff — what a report reads when a sync job, not the report
	 * itself, is what talks to the broker.
	 */
	List<ObservedTrade> all();

	/**
	 * Stores these trades.
	 *
	 * <p>Keyed by the broker's transaction id, so re-writing one replaces it rather than adding a
	 * second — and a duplicated trade is exactly what inflates a realized total with no sign that
	 * it happened.
	 */
	void cache(List<ObservedTrade> trades, Instant at);

	/**
	 * Replaces the slice from {@code from} on with exactly these trades.
	 *
	 * <p>Replace, not merge: a trade cached last week that no longer appears in the broker's
	 * window has been retracted, and an upsert would keep it forever.
	 *
	 * <p>Enrichment is carried over by transaction id before the slice is dropped, so a
	 * reconciliation never un-enriches. Everything before {@code from} is untouched.
	 */
	void replaceWindow(LocalDateTime from, List<ObservedTrade> trades, Instant at,
			RetractionCheck check);

	/** Drops the records with these ids, trade, income or cash alike: they share one collection. */
	void remove(Set<String> ids);

	/**
	 * Whether a trade the fresh window did not mention has genuinely gone from the broker.
	 *
	 * <p>Asked because absence from the window is not absence from the account: a trade whose
	 * timestamp the broker restates to before the cutoff vanishes from the fetch while still
	 * existing.
	 *
	 * <p>Deleted there it is gone for good — it now sits before the window, so no later pass can
	 * fetch it. That is a missing sale, or a sale with no purchase, in a ledger nobody doubts.
	 *
	 * <p>The safe answer is false. A check that cannot reach the broker must keep the row.
	 */
	@FunctionalInterface
	interface RetractionCheck {

		boolean confirmedGone(String txId);
	}

	/** When the deep window was last reconciled — absent on a database that never has been. */
	Optional<Instant> lastReconciled();

	/** Records a completed reconciliation, so the next owed one is a cadence away. */
	void stampReconciled(Instant at);

	/**
	 * Settled sales not yet enriched, oldest first, at most {@code limit} — the backfill's work
	 * list. A sale is what the ledger needs tax for; buys carry none.
	 */
	List<String> unenrichedSettledSales(int limit);

	/**
	 * Executed buys and sales whose price is not stored yet, newest first, at most {@code limit}.
	 * Newest first because the page they are for opens there.
	 */
	List<String> unpriced(int limit);

	/**
	 * Attaches the price the broker executed one cached trade at, and its fee where one is stated.
	 * Never the enrichment stamp: a sale still owes its tax.
	 */
	void price(String id, BigDecimal averagePrice, BigDecimal fee);

	/**
	 * Attaches the detail record's figures to one cached trade. A field the broker reported
	 * empty stays null — absent is a different claim than zero, and the report treats them
	 * differently. Unknown ids are ignored: the trade may have been reconciled away since.
	 */
	void enrich(String id, TaxBreakdown breakdown);

	/**
	 * Withheld tax per enriched sale, by transaction id. An enriched sale whose record showed
	 * no tax maps to zero here — asked-and-none is a known figure, unlike never-asked, which
	 * is simply absent from the map.
	 */
	Map<String, BigDecimal> taxByTransaction();

	/** What one detail record itemised, with when it was asked. */
	record TaxBreakdown(BigDecimal taxTotal, BigDecimal capitalGainsTax,
			BigDecimal solidarityTax, BigDecimal churchTax, BigDecimal feeTotal, Instant at) {
	}
}
