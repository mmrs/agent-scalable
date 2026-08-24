package capital.scalable.agent.broker.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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

	public TradeEnrichmentService(TradeHistoryRepository history, Clock clock,
			@Value("${agent.broker.enrichment-batch}") int batch) {
		this.history = history;
		this.clock = clock;
		this.batch = batch;
	}

	/**
	 * Enriches at most one batch of settled, unenriched sales, oldest first.
	 *
	 * <p>Rate limiting propagates: the caller's cool-off owns that, and finishing the batch
	 * against a refusing broker only deepens the refusal. Any other failure skips the sale,
	 * which stays unenriched and is retried on a later tick.
	 *
	 * @return how many sales were enriched this call
	 */
	/**
	 * Sales whose detail fetch failed, skipped for the rest of this process's life.
	 *
	 * <p>Without it the oldest permanently-failing sale holds a batch slot on every tick and
	 * no newer sale is ever enriched. In-memory on purpose: a restart is the retry.
	 */
	private final Set<String> failed = new HashSet<>();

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
			if (done >= this.batch) {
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
			}
			catch (BrokerException.RateLimited ex) {
				throw ex;
			}
			catch (RuntimeException ex) {
				// Skipped from here on, not retried in a loop: a permanently unfetchable sale
				// would otherwise occupy a batch slot forever. A restart clears the skip list.
				this.failed.add(id);
				log.warn("Enrichment of {} failed; skipped until restart: {}", id, ex.getMessage());
			}
		}
		return new Spent(done, calls);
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
				decimal(taxes, "total_tax"),
				decimal(taxes, "capital_gains_tax"),
				decimal(taxes, "solidarity_tax"),
				decimal(taxes, "church_tax"),
				feeTotal(trade),
				at);
	}

	/** Every fee field the record can carry, summed — null when none was reported at all. */
	private static BigDecimal feeTotal(JsonNode trade) {
		JsonNode amounts = trade.path("trade_transaction_amounts");
		BigDecimal total = null;
		for (BigDecimal fee : new BigDecimal[] { decimal(trade, "fee"),
				decimal(trade, "transactional_fee"), decimal(amounts, "transaction_fee"),
				decimal(amounts, "venue_fee"), decimal(amounts, "crypto_spread_fee") }) {
			if (Objects.nonNull(fee)) {
				total = Objects.isNull(total) ? fee : total.add(fee);
			}
		}
		return total;
	}

	/** Tolerant the way the normaliser's reader is: this broker renders numbers as strings too. */
	private static BigDecimal decimal(JsonNode node, String field) {
		JsonNode value = node.path(field);
		if (value.isNumber()) {
			return value.decimalValue();
		}
		if (value.isTextual()) {
			try {
				return new BigDecimal(value.asText());
			}
			catch (NumberFormatException ex) {
				return null;
			}
		}
		return null;
	}
}
