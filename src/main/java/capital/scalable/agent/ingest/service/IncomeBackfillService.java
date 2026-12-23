package capital.scalable.agent.ingest.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.income.model.ObservedIncome;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Fetches the income the ordinary sync will never see.
 *
 * <p>The sync covers income from the day it started and no earlier: its call asks for a window, and
 * the cold path that once paged the whole history does not run again on a warm cache.
 *
 * <p>Everything older arrived before anything was watching, and this is the one pass that
 * collects it.
 *
 * <p>Explicitly requested, never automatic. A pass that re-read the whole history on every boot
 * would turn a restart loop into a rate-limit incident, and there is nothing to re-read: the
 * records it fetches do not change.
 *
 * <p>Filtered, unlike the sync — asking for four types returns one page of income instead of paging
 * the whole transaction history to find it.
 */
@Slf4j
@Service
public class IncomeBackfillService {

	private final TradeNormaliserService normaliser;

	private final IncomeHistoryRepository income;

	private final Clock clock;

	private final String kinds;

	public IncomeBackfillService(TradeNormaliserService normaliser, IncomeHistoryRepository income,
			Clock clock, @Value("${agent.broker.income-kinds}") String kinds) {
		this.normaliser = normaliser;
		this.income = income;
		this.clock = clock;
		this.kinds = kinds;
	}

	/** What one pass did. {@code alreadyHeld} is the whole answer on a second run. */
	public record Seeded(int fetched, int written, int alreadyHeld, List<String> kinds) {
	}

	/** The configured kinds, as the CLI's repeatable type filter wants them. */
	public List<String> requestedKinds() {
		return List.of(this.kinds.split(",")).stream()
				.map(kind -> kind.strip().toUpperCase(Locale.ROOT))
				.filter(kind -> !kind.isEmpty())
				.toList();
	}

	public Seeded seed(ScClient client) {
		List<String> requested = requestedKinds();
		// Refused, not run: an empty list reaches the CLI as no `--type-filter` at all, and the
		// one bounded call this exists to be becomes a page-through of the whole transaction
		// history. Silent, too — the result would still report a plausible count.
		if (requested.isEmpty()) {
			throw new IllegalStateException(
					"agent.broker.income-kinds is empty, so there is nothing to ask the broker "
							+ "for; set it before running the income backfill.");
		}
		Set<String> before = this.income.all().stream()
				.map(stored -> stored.observed().txId())
				.collect(Collectors.toSet());

		// The same walk the sync uses, so paging, the cursor spelling and deduplication are the
		// ones already proven — only the request differs.
		List<ObservedIncome> fetched = this.normaliser.incomeOfKinds(client, requested);

		Instant now = this.clock.instant();
		// Upsert by transaction id, so a second run is a no-op rather than a duplication — and so
		// enrichment already attached to a record survives being re-fetched.
		this.income.cache(fetched, now);

		int alreadyHeld = (int) fetched.stream().filter(one -> before.contains(one.txId())).count();
		log.info("Income backfill: {} record(s) fetched for {}, {} already held.",
				fetched.size(), requested, alreadyHeld);
		return new Seeded(fetched.size(), fetched.size() - alreadyHeld, alreadyHeld, requested);
	}

}
