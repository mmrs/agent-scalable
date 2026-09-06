package capital.scalable.agent.usage.repository;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import capital.scalable.agent.usage.entity.UsageEventEntity;
import capital.scalable.agent.usage.model.UsageEvent;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.model.UsageSpend;
import capital.scalable.agent.usage.model.UsageTotals;
import capital.scalable.agent.usage.repository.UsageEventDocumentRepository.SummedFigures;
import capital.scalable.agent.usage.service.UsageRecorderService;

/**
 * Writes usage events so a restart does not reset the day's count.
 *
 * <p>Append-only, and the one collection here that is safe to expire: an event is interesting for
 * a few weeks and then is not, which is why {@link UsageEventEntity} declares a TTL while alert state
 * and the lot ledger get none.
 *
 * <p>Every write is best effort. Telemetry that can fail a real call is worse than no telemetry —
 * it turns a full disk into a missed alert — so failures are swallowed here exactly as
 * {@link UsageRecorderService} swallows them at the boundary.
 */
public class MongoUsageEventRepository implements Consumer<UsageEvent> {

	private final UsageEventDocumentRepository documents;

	/** The shared one, not the JVM's: an event's stamp and the day it is filed under agree only if
	 * they come from the same clock. */
	private final Clock clock;

	public MongoUsageEventRepository(UsageEventDocumentRepository documents, Clock clock) {
		this.documents = documents;
		this.clock = clock;
	}

	@Override
	public void accept(UsageEvent event) {
		try {
			// Written per event rather than as a running total, for the same reason the calls are:
			// a day's spend can then be re-sliced by feature or by model afterwards, and a lost
			// write costs one event instead of corrupting a counter.
			this.documents.insert(new UsageEventEntity(null,
					event.day().toString(), event.kind().name(),
					event.command(), event.feature(), this.clock.instant(),
					whole(event, UsageRecorderService.TOKENS_IN),
					whole(event, UsageRecorderService.TOKENS_OUT),
					whole(event, UsageRecorderService.CACHE_READ_TOKENS),
					whole(event, UsageRecorderService.CACHE_WRITE_TOKENS),
					whole(event, UsageRecorderService.THINKING_TOKENS),
					exact(event, UsageRecorderService.COST_USD)));
		}
		catch (RuntimeException ex) {
			// Deliberately silent, and there is nowhere useful to report it from here.
		}
	}

	private static Long whole(UsageEvent event, String name) {
		Number value = event.figures().get(name);
		return Objects.isNull(value) ? null : value.longValue();
	}

	private static Double exact(UsageEvent event, String name) {
		Number value = event.figures().get(name);
		return Objects.isNull(value) ? null : value.doubleValue();
	}

	/** How many calls of a kind were recorded on a day, across every process that ran. */
	public long countFor(LocalDate day, UsageKind kind) {
		try {
			return this.documents.countByDayAndKind(day.toString(), kind.name());
		}
		catch (RuntimeException ex) {
			return 0L;
		}
	}

	/**
	 * What the day's model calls consumed, summed across every process that ran.
	 *
	 * <p>Aggregated on read rather than kept as a running total: the events are already there, and
	 * a counter would answer only the question it was incremented for.
	 */
	public UsageSpend spendFor(LocalDate day) {
		try {
			SummedFigures summed = this.documents.sumFor(day.toString());
			if (Objects.isNull(summed)) {
				return UsageSpend.NONE;
			}
			return new UsageSpend(
					zeroIfNull(summed.tokensIn()), zeroIfNull(summed.tokensOut()),
					zeroIfNull(summed.cacheReadTokens()), zeroIfNull(summed.cacheWriteTokens()),
					zeroIfNull(summed.thinkingTokens()),
					Objects.isNull(summed.costUsd()) ? 0d : summed.costUsd(),
					zeroIfNull(summed.unpricedModelCalls()));
		}
		catch (RuntimeException ex) {
			return UsageSpend.NONE;
		}
	}

	private static long zeroIfNull(Long value) {
		return Objects.isNull(value) ? 0L : value;
	}

	/**
	 * Everything the collection still holds, summed, with the span it covers.
	 *
	 * <p>The span is read from the data rather than from when the agent was first run: the TTL on
	 * {@link UsageEventEntity} means the oldest day here is the oldest day <em>kept</em>, and a total presented
	 * as lifetime when retention has already trimmed it would understate everything.
	 */
	public UsageTotals totals() {
		try {
			SummedFigures summed = this.documents.sumAll();
			return new UsageTotals(
					day(this.documents.findFirstByOrderByDayAsc()),
					day(this.documents.findFirstByOrderByDayDesc()),
					countAll(UsageKind.CLI), countAll(UsageKind.API),
					countAll(UsageKind.HTTP),
					Objects.isNull(summed) ? UsageSpend.NONE : new UsageSpend(
							zeroIfNull(summed.tokensIn()), zeroIfNull(summed.tokensOut()),
							zeroIfNull(summed.cacheReadTokens()),
							zeroIfNull(summed.cacheWriteTokens()),
							zeroIfNull(summed.thinkingTokens()),
							Objects.isNull(summed.costUsd()) ? 0d : summed.costUsd(),
							zeroIfNull(summed.unpricedModelCalls())));
		}
		catch (RuntimeException ex) {
			return UsageTotals.NONE;
		}
	}

	private long countAll(UsageKind kind) {
		return this.documents.countByKind(kind.name());
	}

	private static LocalDate day(Optional<UsageEventEntity> event) {
		return event.map(UsageEventEntity::day).map(LocalDate::parse).orElse(null);
	}

	/**
	 * A recorder that counts in memory and also writes through, so the tally reflects earlier runs
	 * of the process rather than only the current one.
	 */
	public static UsageRecorderService recorderFor(UsageEventDocumentRepository documents, Clock clock) {
		MongoUsageEventRepository log = new MongoUsageEventRepository(documents, clock);
		UsageRecorderService recorder = new UsageRecorderService(clock, log);
		// Both directions. Attaching only the sink writes events that are never read back, which
		// looks identical to not persisting at all.
		recorder.readHistoryFrom(log::countFor);
		recorder.readSpendFrom(log::spendFor);
		recorder.readTotalsFrom(log::totals);
		return recorder;
	}
}
