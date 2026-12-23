package capital.scalable.agent.ingest.service;

import capital.scalable.agent.broker.service.DaySkips;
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
import capital.scalable.agent.broker.service.TradeEnrichmentService;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.income.repository.IncomeHistoryRepository.Figures;

import org.springframework.stereotype.Service;

/**
 * Attaches the broker's gross and withheld figures to cached income.
 *
 * <p>The list feed carries only what reached the account. What was taken out to get there is in the
 * detail record and nowhere else, which is why this costs one read per record — and why the record
 * is cached first and enriched after: a figure that cannot be fetched must not cost the payment.
 *
 * <p>A cash record's {@code tax_details} states a gross and a single tax total. It is not itemised
 * into capital-gains, solidarity and church tax the way a security trade's is, so nothing here
 * splits it — a split nobody reported is an invented number.
 *
 * <p>No budget of its own: the slots are handed in, and they are what the trade enrichment left
 * over. See {@code TradeHistorySyncScheduleService}, which owns the ceiling.
 */
@Slf4j
@Service
public class IncomeEnrichmentService {

	private final IncomeHistoryRepository income;

	private final Clock clock;

	private final DaySkips failed;

	public IncomeEnrichmentService(IncomeHistoryRepository income, Clock clock) {
		this.income = income;
		this.clock = clock;
		this.failed = new DaySkips(clock);
	}

	/**
	 * Enriches at most {@code slots} cached records, oldest first.
	 *
	 * <p>Rate limiting propagates: the caller's cool-off owns that, and finishing the batch against
	 * a refusing broker only deepens the refusal. Any other failure skips the record, which stays
	 * unenriched and is retried the next day.
	 *
	 * @param slots what the tick's shared budget has left; zero or fewer means the trades used it
	 *     all, and income waits for the next tick rather than raising the tick's spend
	 * @return how many records were enriched this call
	 */
	public int enrich(ScClient client, int slots) {
		return enrichSpending(client, slots).enriched();
	}

	/** {@link #enrich}, also saying how many detail reads it cost: a failed one is still spent. */
	public TradeEnrichmentService.Spent enrichSpending(ScClient client, int slots) {
		if (slots <= 0) {
			return new TradeEnrichmentService.Spent(0, 0);
		}
		int done = 0;
		int calls = 0;
		// Over-fetch by the skip list, so skipped records do not eat the slots they no longer
		// deserve — the trade path's arithmetic, for the trade path's reason.
		for (String id : this.income.unenriched(slots + this.failed.size())) {
			if (this.failed.contains(id)) {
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
				this.income.enrich(id, figuresOf(id, result, Instant.now(this.clock)));
				done++;
			}
			catch (BrokerException.RateLimited | BrokerException.SessionExpired
					| BrokerException.NotAllowListed | BrokerException.NotInstalled ex) {
				// None of these is about the record: every later read would fail alike and be skipped.
				throw ex;
			}
			catch (RuntimeException ex) {
				this.failed.add(id);
				log.warn("Income enrichment of {} failed; skipped for today: {}", id,
						ex.getMessage());
			}
		}
		return new TradeEnrichmentService.Spent(done, calls);
	}

	private static Figures figuresOf(String id, JsonNode result, Instant at) {
		JsonNode cash = result.path("cash");
		if (cash.isMissingNode() || cash.isNull() || cash.isEmpty()) {
			throw new BrokerException(
					"detail record for " + id + " carries no cash section; kept for retry");
		}
		JsonNode taxes = cash.path("tax_details");
		if (taxes.isMissingNode() || taxes.isNull() || taxes.isEmpty()) {
			// Asked and none, not never-asked: the cash section is present and complete, and the
			// broker simply reports no withholding — what a payment under the tax-free allowance
			// looks like.
			//
			// The distinction the trade path already draws in taxByTransaction. Refusing instead
			// re-asks for ever: these records will never gain a block they were never going to
			// have, and each day pays a call to be told so again.
			BigDecimal net = BrokerJson.decimal(cash, "amount");
			if (Objects.isNull(net)) {
				throw new BrokerException("detail record for " + id
						+ " states neither tax nor an amount; kept for retry");
			}
			// Gross equals net because nothing was taken — arithmetic on a stated zero, not a
			// figure invented to fill a gap.
			return new Figures(net, BigDecimal.ZERO, at);
		}
		BigDecimal gross = BrokerJson.decimal(taxes, "gross_amount");
		BigDecimal tax = BrokerJson.decimal(taxes, "tax_amount");
		if (Objects.isNull(gross) || Objects.isNull(tax)) {
			// A block that arrived without one of the two figures it exists for is incomplete.
			//
			// Both are required, not just the gross: stamping a record whose tax half is missing
			// makes the report count it as covered and print 0.00 withheld, stating that nothing
			// was taken.
			//
			// An absent block deliberately does not make that claim, and afterwards the row cannot
			// be told apart from a payment genuinely under the allowance.
			throw new BrokerException("detail record for " + id + " states "
					+ (Objects.isNull(gross) ? "no gross amount" : "no tax amount")
					+ "; kept for retry");
		}
		return new Figures(gross, tax, at);
	}
}
