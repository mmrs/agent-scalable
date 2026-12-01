package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.engine.model.Trade;

import org.springframework.stereotype.Service;

/**
 * Realized profit and loss, FIFO.
 *
 * <p>Each sale is matched against the oldest still-open buys for that instrument — the method Scalable
 * and German tax use — so a realized figure always names the purchase it refers to.
 *
 * <p>Settled cash, and it must say so: {@code amount} is what moved, already net of the tax
 * withheld at settlement — the detail records state market_valuation − tax_amount =
 * total_amount.
 *
 * <p>So a pre-withholding gross is derived by ADDING stored tax back, never by subtracting
 * it again. Gross of order fees, which arrive as separate cash rows this ledger drops.
 *
 * <p>This class once claimed the opposite on both counts, and each claim reached a user as
 * fact before the feed disproved it.
 *
 * <p>Current holdings are irrelevant here: this answers "did the things I sold make money", not "am I
 * up on paper".
 *
 * <p>A sale with no matching buy (transferred in, or older than the broker's history reaches) has
 * no cost basis. It is reported as unmatched and never guessed at — inventing a basis would
 * produce a plausible, wrong tax figure.
 */
@Service
public class RealizedLedgerService {

	/** One realized event: shares sold, matched to what they cost. */
	public record Sale(
			LocalDate when,
			String isin,
			String name,
			BigDecimal quantity,
			BigDecimal proceeds,
			BigDecimal cost,

			/** Withheld at settlement per the broker's detail record; null until enriched. */
			BigDecimal tax) {

		/**
		 * The gain before withholding — null while the tax is simply not known.
		 *
		 * <p>Added, not subtracted: a settled amount is the cash that moved, already net of
		 * the tax the broker withheld, as the detail records state (market_valuation −
		 * tax_amount = total_amount). Subtracting again counted the tax twice.
		 */
		public BigDecimal grossGain() {
			return Objects.isNull(this.tax) ? null : gain().add(this.tax);
		}

		public BigDecimal gain() {
			return this.proceeds.subtract(this.cost);
		}

		/** Null when the matched cost was zero — a percentage return on nothing is not a number. */
		public BigDecimal gainPercent() {
			if (this.cost.compareTo(BigDecimal.ZERO) == 0) {
				return null;
			}
			return this.proceeds.divide(this.cost, Decimals.MATH)
					.subtract(BigDecimal.ONE)
					.multiply(new BigDecimal("100"));
		}
	}

	/** Shares sold that no buy in the available history accounts for. */
	public record Unmatched(LocalDate when, String isin, String name, BigDecimal quantity) {
	}

	public record Report(List<Sale> sales, List<Unmatched> unmatched, String currency) {

		public BigDecimal total() {
			return this.sales.stream().map(Sale::gain).reduce(BigDecimal.ZERO, BigDecimal::add);
		}

		/** Sales whose withheld tax is stored — the coverage every net figure must state. */
		public long enrichedSales() {
			return this.sales.stream().filter(sale -> Objects.nonNull(sale.tax())).count();
		}

		/** The tax actually stored, summed. Never an estimate: unknown contributes nothing. */
		public BigDecimal knownTax() {
			return this.sales.stream().map(Sale::tax).filter(Objects::nonNull)
					.reduce(BigDecimal.ZERO, BigDecimal::add);
		}

		/**
		 * The total before withholding — the settled total plus every stored tax, gross only
		 * as far as the stated coverage reaches. The settled total itself is already net.
		 */
		public BigDecimal grossBeforeWithholding() {
			return total().add(knownTax());
		}
	}

	/** One still-open purchase, consumed oldest-first. */
	private static final class Lot {

		private BigDecimal remaining;

		private final BigDecimal costPerShare;

		private Lot(BigDecimal remaining, BigDecimal costPerShare) {
			this.remaining = remaining;
			this.costPerShare = costPerShare;
		}
	}

	/**
	 * @param trades must be in chronological order; FIFO is meaningless otherwise
	 * @param taxByTrade withheld tax per sell trade, keyed by the trade instances themselves — an
	 *     identity map, because two distinct sales can agree on every field. A sale with no entry
	 *     stays tax-unknown, never tax-zero.
	 */
	public Report compute(List<Trade> trades, String currency, Map<Trade, BigDecimal> taxByTrade) {
		return run(trades, currency, taxByTrade, null);
	}

	/**
	 * Each sale's own match, keyed by the sell trade instance. A sale matched only in part appears
	 * with just the quantity that was; the caller compares it with what was sold.
	 */
	public Map<Trade, Sale> matchEach(List<Trade> trades, Map<Trade, BigDecimal> taxByTrade) {
		Map<Trade, Sale> each = new IdentityHashMap<>();
		run(trades, null, taxByTrade, each);
		return each;
	}

	private Report run(List<Trade> trades, String currency, Map<Trade, BigDecimal> taxByTrade,
			Map<Trade, Sale> each) {
		Map<String, Deque<Lot>> open = new HashMap<>();
		List<Sale> sales = new ArrayList<>();
		List<Unmatched> unmatched = new ArrayList<>();

		for (Trade trade : trades) {
			BigDecimal pricePerShare = trade.pricePerShare();
			if (Objects.isNull(pricePerShare)) {
				continue;
			}
			if (trade.kind() == Trade.Kind.BUY) {
				open.computeIfAbsent(trade.isin(), key -> new ArrayDeque<>())
						.addLast(new Lot(trade.quantity(), pricePerShare));
				continue;
			}
			int before = sales.size();
			consume(open, trade, pricePerShare, taxByTrade.get(trade), sales, unmatched);
			if (Objects.nonNull(each) && sales.size() > before) {
				each.put(trade, sales.getLast());
			}
		}

		sales.sort(Comparator.comparing(Sale::when));
		return new Report(List.copyOf(sales), List.copyOf(unmatched), currency);
	}

	private static void consume(Map<String, Deque<Lot>> open, Trade sale, BigDecimal pricePerShare,
			BigDecimal tax, List<Sale> sales, List<Unmatched> unmatched) {
		Deque<Lot> queue = open.computeIfAbsent(sale.isin(), key -> new ArrayDeque<>());
		BigDecimal remaining = sale.quantity();
		BigDecimal cost = BigDecimal.ZERO;
		BigDecimal matched = BigDecimal.ZERO;

		while (remaining.compareTo(BigDecimal.ZERO) > 0 && !queue.isEmpty()) {
			Lot oldest = queue.peekFirst();
			BigDecimal take = remaining.min(oldest.remaining);
			cost = cost.add(take.multiply(oldest.costPerShare));
			matched = matched.add(take);
			oldest.remaining = oldest.remaining.subtract(take);
			remaining = remaining.subtract(take);
			// Exhausted means zero, not negative. Testing for negative left a spent lot at the head of
			// the queue, after which every pass took zero shares and changed nothing — an infinite loop
			// reached by any sale spanning two lots. The caller is an MCP tool, so it simply never returns.
			if (oldest.remaining.compareTo(BigDecimal.ZERO) <= 0) {
				queue.removeFirst();
			}
		}

		if (matched.compareTo(BigDecimal.ZERO) > 0) {
			// Tax attaches only when the sale matched in full: the broker stated it for the
			// whole sale, and prorating it onto a partial match would manufacture a figure
			// nobody stated. A partial sale stays tax-unknown and is counted as such.
			boolean whole = remaining.compareTo(BigDecimal.ZERO) == 0;
			sales.add(new Sale(sale.when(), sale.isin(), sale.name(), matched,
					pricePerShare.multiply(matched), cost, whole ? tax : null));
		}
		if (remaining.compareTo(BigDecimal.ZERO) > 0) {
			unmatched.add(new Unmatched(sale.when(), sale.isin(), sale.name(), remaining));
		}
	}
}
