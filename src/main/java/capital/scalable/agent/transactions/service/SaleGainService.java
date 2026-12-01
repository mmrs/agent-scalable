package capital.scalable.agent.transactions.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.engine.service.RealizedLedgerService.Sale;

/**
 * What each stored sale gained, matched FIFO against the purchases before it.
 *
 * <p>Store-only, like the page it serves. A sale the stored purchases cover only in part carries
 * the gain of the units they do cover, which is the figure the P/L report counts, and says so; the
 * rest has no cost basis and is never guessed at. A sale none covers has no entry.
 */
@Service
public class SaleGainService {

	/**
	 * One sale's gain, from the same ledger the P/L report uses.
	 *
	 * @param gain settled proceeds less matched cost, so already net of the tax withheld
	 * @param percent the gain on that cost; null when the cost was zero
	 * @param beforeTax the gain with the stored tax added back; null while the tax is not stored,
	 *     and for a part-matched sale, whose tax the broker stated for the whole
	 * @param matched the units the stored purchases cover
	 * @param sold the units the sale sold; more than matched where the history holds no purchase for the rest
	 */
	public record Gain(BigDecimal gain, BigDecimal percent, BigDecimal beforeTax, BigDecimal matched,
			BigDecimal sold) {
	}

	private final TradeHistoryRepository history;

	private final RealizedLedgerService ledger;

	private final String currency;

	public SaleGainService(TradeHistoryRepository history, RealizedLedgerService ledger,
			@Value("${agent.currency}") String currency) {
		this.history = history;
		this.ledger = ledger;
		this.currency = currency;
	}

	/** The gain of each of these sales that has any matched purchase, by transaction id. */
	public Map<String, Gain> forSales(Collection<String> ids) {
		if (ids.isEmpty()) {
			return Map.of();
		}
		// What the ledger reads, in the order it reads it: a foreign-currency trade stays out, since
		// paired with euro lots it yields a plausible, wrong figure.
		List<ObservedTrade> observed = this.history.all().stream()
				.filter(each -> !each.cancelled())
				.filter(each -> Objects.isNull(each.currency()) || each.currency().equalsIgnoreCase(this.currency))
				.sorted(Comparator.comparing(ObservedTrade::at)
						.thenComparing(each -> each.trade().kind() == Trade.Kind.SELL ? 1 : 0)
						.thenComparing(ObservedTrade::txId))
				.toList();
		Map<String, BigDecimal> stored = this.history.taxByTransaction();
		Map<Trade, BigDecimal> taxes = new IdentityHashMap<>();
		Map<Trade, String> idOf = new IdentityHashMap<>();
		for (ObservedTrade one : observed) {
			idOf.put(one.trade(), one.txId());
			if (stored.containsKey(one.txId())) {
				taxes.put(one.trade(), stored.get(one.txId()));
			}
		}
		Map<Trade, Sale> sales = this.ledger.matchEach(observed.stream().map(ObservedTrade::trade).toList(), taxes);

		Map<String, Gain> found = new HashMap<>();
		sales.forEach((trade, sale) -> {
			String id = idOf.get(trade);
			if (ids.contains(id)) {
				BigDecimal percent = sale.gainPercent();
				found.put(id, new Gain(sale.gain(),
						Objects.isNull(percent) ? null : percent.setScale(1, RoundingMode.HALF_UP),
						sale.grossGain(), sale.quantity(), trade.quantity()));
			}
		});
		return found;
	}
}
