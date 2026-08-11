package capital.scalable.agent.usage.repository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

import org.bson.Document;

import capital.scalable.agent.usage.UsageRecorder;
import capital.scalable.agent.usage.entity.UsageEvent;

import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * Writes usage events so a restart does not reset the day's count.
 *
 * <p>Append-only, and the one collection here that is safe to expire: an event is interesting for
 * a few weeks and then is not, which is why {@link UsageEvent} declares a TTL while alert state
 * and the lot ledger get none.
 *
 * <p>Every write is best effort. Telemetry that can fail a real call is worse than no telemetry —
 * it turns a full disk into a missed alert — so failures are swallowed here exactly as
 * {@link UsageRecorder} swallows them at the boundary.
 */
public class MongoUsageLog implements Consumer<UsageRecorder.Event> {

	static final String COLLECTION = "usage_events";

	private final MongoOperations mongo;

	public MongoUsageLog(MongoOperations mongo) {
		this.mongo = mongo;
	}

	@Override
	public void accept(UsageRecorder.Event event) {
		try {
			// Written per event rather than as a running total, for the same reason the calls are:
			// a day's spend can then be re-sliced by feature or by model afterwards, and a lost
			// write costs one event instead of corrupting a counter.
			this.mongo.insert(new UsageEvent(null,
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
			return this.mongo.count(Query.query(Criteria.where("day").is(day.toString())
					.and("kind").is(kind.name())), COLLECTION);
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
			Document group = new Document("_id", null);
			UsageRecorder.FIGURES.forEach(name -> group.append(name,
					new Document("$sum", "$" + name)));
			Document summed = this.mongo.getCollection(COLLECTION)
					.aggregate(List.of(
							new Document("$match", new Document("day", day.toString())),
							new Document("$group", group)))
					.first();
			if (summed == null) {
				return UsageRecorder.Spend.NONE;
			}
			return new UsageRecorder.Spend(
					whole(summed, UsageRecorder.TOKENS_IN),
					whole(summed, UsageRecorder.TOKENS_OUT),
					whole(summed, UsageRecorder.CACHE_READ_TOKENS),
					whole(summed, UsageRecorder.CACHE_WRITE_TOKENS),
					exact(summed, UsageRecorder.COST_USD));
		}
		catch (RuntimeException ex) {
			return UsageRecorder.Spend.NONE;
		}
	}

	private static long whole(Document summed, String name) {
		return Math.round(exact(summed, name));
	}

	private static double exact(Document summed, String name) {
		Object value = summed.get(name);
		return value instanceof Number number ? number.doubleValue() : 0d;
	}

	/**
	 * A recorder that counts in memory and also writes through, so the tally reflects earlier runs
	 * of the process rather than only the current one.
	 */
	public static UsageRecorder recorderFor(MongoOperations mongo, Clock clock) {
		MongoUsageLog log = new MongoUsageLog(mongo);
		UsageRecorder recorder = new UsageRecorder(clock, log);
		// Both directions. Attaching only the sink writes events that are never read back, which
		// looks identical to not persisting at all.
		recorder.readHistoryFrom(log::countFor);
		recorder.readSpendFrom(log::spendFor);
		return recorder;
	}
}
