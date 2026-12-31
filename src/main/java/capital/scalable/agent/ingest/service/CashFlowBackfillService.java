package capital.scalable.agent.ingest.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.repository.CashFlowHistoryRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Fetches the cash movements the ordinary sync will never see.
 *
 * <p>The sync covers movements from the day it started and no earlier: its call asks for a window,
 * and the cold path that once paged the whole history does not run again on a warm cache.
 *
 * <p>Explicitly requested, never automatic. A pass re-reading the whole history on every boot would
 * turn a restart loop into a rate-limit incident, and there is nothing to re-read.
 *
 * <p>Filtered, unlike the sync — asking for these types returns one page of movements instead of
 * paging the whole transaction history to find them.
 */
@Slf4j
@Service
public class CashFlowBackfillService {

	private final TradeNormaliserService normaliser;

	private final CashFlowHistoryRepository cash;

	private final Clock clock;

	private final String kinds;

	public CashFlowBackfillService(TradeNormaliserService normaliser,
			CashFlowHistoryRepository cash, Clock clock,
			@Value("${agent.broker.cash-kinds}") String kinds) {
		this.normaliser = normaliser;
		this.cash = cash;
		this.clock = clock;
		this.kinds = kinds;
	}

	/** What one pass did. {@code alreadyHeld} is the whole answer on a second run. */
	public record Seeded(int fetched, int written, int alreadyHeld, List<String> kinds) {
	}

	/**
	 * The configured kinds, as the CLI's repeatable type filter wants them.
	 *
	 * <p>Checked against {@link CashFlowKind}, which is the allow-list that decides what is
	 * stored. This setting only shapes what the broker is asked for.
	 *
	 * <p>So a kind named here and unknown there is fetched and then discarded — reported as
	 * {@code fetched: 0}, with nothing saying why.
	 */
	public List<String> requestedKinds() {
		List<String> requested = List.of(this.kinds.split(",")).stream()
				.map(kind -> kind.strip().toUpperCase(Locale.ROOT))
				.filter(kind -> !kind.isEmpty())
				.toList();
		List<String> unknown = requested.stream()
				.filter(kind -> CashFlowKind.of(kind).isEmpty())
				.toList();
		if (!unknown.isEmpty()) {
			throw new IllegalStateException(
					"agent.broker.cash-kinds names %s, which CashFlowKind does not know; the "
							.formatted(unknown)
							+ "broker would be asked for them and every row discarded. Add them to "
							+ "the enum or remove them from the setting.");
		}
		return requested;
	}

	public Seeded seed(ScClient client) {
		List<String> requested = requestedKinds();
		// Refused, not run: an empty list reaches the CLI as no `--type-filter` at all, and the one
		// bounded call this exists to be becomes a page-through of the whole transaction history.
		if (requested.isEmpty()) {
			throw new IllegalStateException(
					"agent.broker.cash-kinds is empty, so there is nothing to ask the broker "
							+ "for; set it before running the cash backfill.");
		}
		Set<String> before = Stream.concat(this.cash.all().stream(), this.cash.fees().stream())
				.map(ObservedCashFlow::txId)
				.collect(Collectors.toSet());

		// The same walk the sync uses, so paging, the cursor spelling and deduplication are the
		// ones already proven — only the request differs.
		List<ObservedCashFlow> fetched = this.normaliser.cashFlowsOfKinds(client, requested);

		Instant now = this.clock.instant();
		// Upsert by transaction id, so a second run is a no-op rather than a duplication.
		this.cash.cache(fetched, now);

		int alreadyHeld = (int) fetched.stream().filter(one -> before.contains(one.txId())).count();
		log.info("Cash backfill: {} movement(s) fetched for {}, {} already held.",
				fetched.size(), requested, alreadyHeld);
		return new Seeded(fetched.size(), fetched.size() - alreadyHeld, alreadyHeld, requested);
	}
}
