package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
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
 * <p>Gross of order fees and of tax, and it must say so: {@code amount} is exactly quantity times
 * price, with fees arriving as separate cash rows this ledger drops. This class once claimed the
 * opposite, and that claim reached a user as fact before the feed disproved it.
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
			BigDecimal cost) {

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
	 */
	public Report compute(List<Trade> trades, String currency) {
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
			consume(open, trade, pricePerShare, sales, unmatched);
		}

		sales.sort(Comparator.comparing(Sale::when));
		return new Report(List.copyOf(sales), List.copyOf(unmatched), currency);
	}

	private static void consume(Map<String, Deque<Lot>> open, Trade sale, BigDecimal pricePerShare,
			List<Sale> sales, List<Unmatched> unmatched) {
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
			sales.add(new Sale(sale.when(), sale.isin(), sale.name(), matched,
					pricePerShare.multiply(matched), cost));
		}
		if (remaining.compareTo(BigDecimal.ZERO) > 0) {
			unmatched.add(new Unmatched(sale.when(), sale.isin(), sale.name(), remaining));
		}
	}
}
