package capital.scalable.agent.broker.service;

import capital.scalable.agent.broker.client.BrokerJson;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.broker.repository.TradeHistoryRepository.TaxBreakdown;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Attaches the broker's per-trade tax and fee itemisation to cached sales.
 *
 * <p>The transactions feed never carries these figures — only the detail record does, one call
 * per trade — so enrichment is budgeted per sync tick rather than done in a burst: the batch is
 * a read budget, and the backfill of history simply takes as many ticks as it takes.
 *
 * <p>A field the broker reports empty stays null. Absent and zero are different claims, and the
 * P&amp;L report only ever computes net from figures that were actually stored.
 */
@Slf4j
@Service
public class TradeEnrichmentService {

	private final TradeHistoryRepository history;

	private final Clock clock;

	private final int batch;

	private final DaySkips failed;

	private final DaySkips priceless;

	public TradeEnrichmentService(TradeHistoryRepository history, Clock clock,
			@Value("${agent.broker.enrichment-batch}") int batch) {
		this.history = history;
		this.clock = clock;
		this.batch = batch;
		this.failed = new DaySkips(clock);
		this.priceless = new DaySkips(clock);
	}

	/**
	 * The per-tick detail-read ceiling — shared, not per kind.
	 *
	 * <p>Read by the sync so income can take what sales leave: a tick's spend must not grow
	 * because a second kind of record now wants enriching.
	 */
	public int batch() {
		return this.batch;
	}

	/**
	 * What one call did: how many sales gained their figures, and how many detail reads that cost.
	 *
	 * <p>The two differ whenever a fetch fails — a failure spends the call and enriches nothing —
	 * and the caller needs the second number, not the first, to keep a tick's spend inside the
	 * shared budget.
	 */
	public record Spent(int enriched, int calls) {
	}

	/** How many sales gained their figures. {@link #enrichSpending} also says what it cost. */
	public int enrich(ScClient client) {
		return enrichSpending(client).enriched();
	}

	/**
	 * Enriches at most one batch of settled, unenriched sales, oldest first.
	 *
	 * <p>Rate limiting propagates: the caller's cool-off owns that, and finishing the batch
	 * against a refusing broker only deepens the refusal. Any other failure skips the sale,
	 * which stays unenriched and is retried the next day.
	 *
	 * @return how many sales were enriched, and the reads it cost
	 */
	public Spent enrichSpending(ScClient client) {
		// Zero is off, the reading every other window in this section gets — and it must be
		// caught here: a limit of zero reaches Mongo as UNLIMITED, so the "budget" would
		// become one detail call per unenriched sale in a single tick.
		if (this.batch <= 0) {
			return new Spent(0, 0);
		}
		int done = 0;
		int calls = 0;
		for (String id : this.history.unenrichedSettledSales(this.batch + this.failed.size())) {
			if (this.failed.contains(id)) {
				continue;
			}
			if (calls >= this.batch) {
				break;
			}
			try {
				// Counted before the call, not after: a call that throws was still spent, and
				// the whole point of this figure is what the broker was actually asked for.
				calls++;
				JsonNode result = client
						.run("broker transaction details", Map.of("transaction_id", id))
						.path("result");
				this.history.enrich(id, breakdownOf(id, result, Instant.now(this.clock)));
				done++;
				// The same record states the price, so the sale need not be read twice for it.
				BigDecimal price = BrokerJson.decimal(result.path("security_trade"), "average_price");
				if (Objects.nonNull(price)) {
					this.history.price(id, price, null);
				}
			}
			catch (BrokerException.RateLimited | BrokerException.SessionExpired
					| BrokerException.NotAllowListed | BrokerException.NotInstalled ex) {
				// None of these is about the record: every later read would fail alike and be skipped.
				throw ex;
			}
			catch (RuntimeException ex) {
				this.failed.add(id);
				log.warn("Enrichment of {} failed; skipped for today: {}", id, ex.getMessage());
			}
		}
		return new Spent(done, calls);
	}

	/**
	 * Stores the execution price of at most {@code slots} trades, newest first.
	 *
	 * <p>The price is the broker's own figure, never the amount over the units: that amount can
	 * carry a fee or the tax withheld.
	 *
	 * @param slots what the tick's shared budget has left
	 * @return how many trades gained their price this call
	 */
	public int priceTrades(ScClient client, int slots) {
		if (slots <= 0) {
			return 0;
		}
		int calls = 0;
		int done = 0;
		for (String id : this.history.unpriced(slots + this.priceless.size())) {
			if (this.priceless.contains(id)) {
				continue;
			}
			if (calls >= slots) {
				break;
			}
			calls++;
			try {
				JsonNode result = client
						.run("broker transaction details", Map.of("transaction_id", id))
						.path("result");
				// An IPO allocation states its price on the non-trade record instead.
				JsonNode trade = result.path("security_trade").isObject()
						? result.path("security_trade") : result.path("non_trade_security");
				BigDecimal price = BrokerJson.decimal(trade, "average_price");
				if (Objects.isNull(price)) {
					throw new BrokerException("detail record for " + id + " states no average price");
				}
				this.history.price(id, price, feeTotal(trade));
				done++;
			}
			catch (BrokerException.RateLimited | BrokerException.SessionExpired
					| BrokerException.NotAllowListed | BrokerException.NotInstalled ex) {
				// None of these is about the record: every later read would fail alike and be skipped.
				throw ex;
			}
			catch (RuntimeException ex) {
				this.priceless.add(id);
				log.warn("Price of {} could not be read; skipped for today: {}", id, ex.getMessage());
			}
		}
		return done;
	}

	private static TaxBreakdown breakdownOf(String id, JsonNode result, Instant at) {
		JsonNode trade = result.path("security_trade");
		// A record with no trade section parsed to nothing, and stamping nothing as enriched
		// would report unknown tax as known-zero forever. Failing keeps the sale retryable.
		if (trade.isMissingNode() || trade.isNull() || trade.isEmpty()) {
			throw new BrokerException(
					"detail record for " + id + " carries no security_trade; kept for retry");
		}
		JsonNode taxes = trade.path("aggregated_transaction_taxes");
		// Same refusal as above, one level down: stamping a sale whose tax block never arrived
		// would turn "not stated" into "stated as zero" the moment taxByTransaction reads it.
		if (taxes.isMissingNode() || taxes.isNull() || taxes.isEmpty()) {
			throw new BrokerException(
					"detail record for " + id + " carries no tax block; kept for retry");
		}
		return new TaxBreakdown(
				BrokerJson.decimal(taxes, "total_tax"),
				BrokerJson.decimal(taxes, "capital_gains_tax"),
				BrokerJson.decimal(taxes, "solidarity_tax"),
				BrokerJson.decimal(taxes, "church_tax"),
				feeTotal(trade),
				at);
	}

	/** Every fee field the record can carry, summed — null when none was reported at all. */
	private static BigDecimal feeTotal(JsonNode trade) {
		JsonNode amounts = trade.path("trade_transaction_amounts");
		BigDecimal total = null;
		for (BigDecimal fee : new BigDecimal[] { BrokerJson.decimal(trade, "fee"),
				BrokerJson.decimal(trade, "transactional_fee"), BrokerJson.decimal(amounts, "transaction_fee"),
				BrokerJson.decimal(amounts, "venue_fee"), BrokerJson.decimal(amounts, "crypto_spread_fee") }) {
			if (Objects.nonNull(fee)) {
				total = Objects.isNull(total) ? fee : total.add(fee);
			}
		}
		return total;
	}
}
