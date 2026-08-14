package capital.scalable.agent.usage.repository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import capital.scalable.agent.usage.UsageRecorder;
import capital.scalable.agent.usage.entity.UsageEventEntity;
import capital.scalable.agent.usage.repository.UsageEventDocumentRepository.SummedFigures;

/**
 * Writes usage events so a restart does not reset the day's count.
 *
 * <p>Append-only, and the one collection here that is safe to expire: an event is interesting for
 * a few weeks and then is not, which is why {@link UsageEventEntity} declares a TTL while alert state
 * and the lot ledger get none.
 *
 * <p>Every write is best effort. Telemetry that can fail a real call is worse than no telemetry —
 * it turns a full disk into a missed alert — so failures are swallowed here exactly as
 * {@link UsageRecorder} swallows them at the boundary.
 */
public class MongoUsageEventRepository implements Consumer<UsageRecorder.Event> {

	private final UsageEventDocumentRepository documents;

	public MongoUsageEventRepository(UsageEventDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public void accept(UsageRecorder.Event event) {
		try {
			// Written per event rather than as a running total, for the same reason the calls are:
			// a day's spend can then be re-sliced by feature or by model afterwards, and a lost
			// write costs one event instead of corrupting a counter.
			this.documents.insert(new UsageEventEntity(null,
					event.day().toString(), event.kind().name(),
					event.command(), event.feature(), Instant.now(),
					whole(event, UsageRecorder.TOKENS_IN),
					whole(event, UsageRecorder.TOKENS_OUT),
					whole(event, UsageRecorder.CACHE_READ_TOKENS),
					whole(event, UsageRecorder.CACHE_WRITE_TOKENS),
					exact(event, UsageRecorder.COST_USD)));
		}
		catch (RuntimeException ex) {
			// Deliberately silent, and there is nowhere useful to report it from here.
		}
	}

	private static Long whole(UsageRecorder.Event event, String name) {
		Number value = event.figures().get(name);
		return value == null ? null : value.longValue();
	}

	private static Double exact(UsageRecorder.Event event, String name) {
		Number value = event.figures().get(name);
		return value == null ? null : value.doubleValue();
	}

	/** How many calls of a kind were recorded on a day, across every process that ran. */
	public long countFor(LocalDate day, UsageRecorder.Kind kind) {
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
	public UsageRecorder.Spend spendFor(LocalDate day) {
		try {
			SummedFigures summed = this.documents.sumFor(day.toString());
			if (Objects.isNull(summed)) {
				return UsageRecorder.Spend.NONE;
			}
			return new UsageRecorder.Spend(
					zeroIfNull(summed.tokensIn()), zeroIfNull(summed.tokensOut()),
					zeroIfNull(summed.cacheReadTokens()), zeroIfNull(summed.cacheWriteTokens()),
					summed.costUsd() == null ? 0d : summed.costUsd());
		}
		catch (RuntimeException ex) {
			return UsageRecorder.Spend.NONE;
		}
	}

	private static long zeroIfNull(Long value) {
		return value == null ? 0L : value;
	}

	/**
	 * Everything the collection still holds, summed, with the span it covers.
	 *
	 * <p>The span is read from the data rather than from when the agent was first run: the TTL on
	 * {@link UsageEventEntity} means the oldest day here is the oldest day <em>kept</em>, and a total presented
	 * as lifetime when retention has already trimmed it would understate everything.
	 */
	public UsageRecorder.Totals totals() {
		try {
			SummedFigures summed = this.documents.sumAll();
			return new UsageRecorder.Totals(
					day(this.documents.findFirstByOrderByDayAsc()),
					day(this.documents.findFirstByOrderByDayDesc()),
					countAll(UsageRecorder.Kind.CLI), countAll(UsageRecorder.Kind.API),
					countAll(UsageRecorder.Kind.HTTP),
					summed == null ? UsageRecorder.Spend.NONE : new UsageRecorder.Spend(
							zeroIfNull(summed.tokensIn()), zeroIfNull(summed.tokensOut()),
							zeroIfNull(summed.cacheReadTokens()),
							zeroIfNull(summed.cacheWriteTokens()),
							summed.costUsd() == null ? 0d : summed.costUsd()));
		}
		catch (RuntimeException ex) {
			return UsageRecorder.Totals.NONE;
		}
	}

	private long countAll(UsageRecorder.Kind kind) {
		return this.documents.countByKind(kind.name());
	}

	private static LocalDate day(Optional<UsageEventEntity> event) {
		return event.map(UsageEventEntity::day).map(LocalDate::parse).orElse(null);
	}

	/**
	 * A recorder that counts in memory and also writes through, so the tally reflects earlier runs
	 * of the process rather than only the current one.
	 */
	public static UsageRecorder recorderFor(UsageEventDocumentRepository documents, Clock clock) {
		MongoUsageEventRepository log = new MongoUsageEventRepository(documents);
		UsageRecorder recorder = new UsageRecorder(clock, log);
		// Both directions. Attaching only the sink writes events that are never read back, which
		// looks identical to not persisting at all.
		recorder.readHistoryFrom(log::countFor);
		recorder.readSpendFrom(log::spendFor);
		recorder.readTotalsFrom(log::totals);
		return recorder;
	}
}
