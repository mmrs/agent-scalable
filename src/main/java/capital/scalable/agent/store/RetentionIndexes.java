package capital.scalable.agent.store;

import java.time.Duration;
import java.util.List;

import capital.scalable.agent.config.AgentProperties;

import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.index.Index;

/**
 * Applies retention to the collections that may expire, and only to those.
 *
 * <p>Replaces what a migration framework would do here, but not by re-declaring the index:
 * MongoDB rejects a same-named index with different options (error 85, IndexOptionsConflict), so
 * {@code createIndex} cannot retune a TTL. An existing window is changed with {@code collMod}
 * instead, which alters it in place and never leaves a period with no window enforced. The result
 * is convergent: a retention window edited in configuration takes effect on the next boot with no
 * changelog to author (design D11).
 *
 * <p>The window is read from configuration, never written here as a literal — a TTL is a window
 * like any other threshold, and the architecture test treats it as one.
 *
 * <p>Deliberately absent: alert state, cycle state and the lot ledger. Expiring those corrupts
 * behaviour rather than reclaiming space — re-firing alerts the user has seen, erasing the
 * timestamp used to detect missed cycles, and destroying FIFO cost basis. {@code
 * NoTtlOnDurableStateTest} fails the build if one is ever added.
 */
public class RetentionIndexes {

	private static final org.slf4j.Logger log =
			org.slf4j.LoggerFactory.getLogger(RetentionIndexes.class);

	static final String USAGE_EVENTS = "usage_events";

	/** The field every expiring document carries, and which the TTL index is built on. */
	static final String RECORDED_AT = "recordedAt";

	private final MongoOperations mongo;

	private final AgentProperties properties;

	public RetentionIndexes(MongoOperations mongo, AgentProperties properties) {
		this.mongo = mongo;
		this.properties = properties;
	}

	/**
	 * Collections that may expire, paired with the configured window for each.
	 *
	 * <p>Only the usage journal. A {@code snapshots} collection was declared here before anything
	 * wrote it — this server keeps no snapshot store — so retention was being applied to a
	 * collection that never existed while the one that actually grows had none. The constant went
	 * with the plan: the 818 snapshots the previous system accumulated were never read by anything
	 * but three skills that now ask {@code get_portfolio_status} instead, so persisting them here
	 * would be building storage for a use nobody has made.
	 */
	public List<Retention> declared() {
		return List.of(new Retention(USAGE_EVENTS, this.properties.usage().retention()));
	}

	/**
	 * Applies every declared window, reporting what it did.
	 *
	 * <p>Never throws: retention is housekeeping, and a database that refuses {@code collMod} —
	 * some hosted tiers restrict it — is a reason to keep monitoring with a stale window, not to
	 * refuse to start. It is logged at warning level precisely because it is survivable: the
	 * failure that matters is the silent one, where nothing expires and nothing says so.
	 */
	public void applyAndReport() {
		try {
			apply();
			for (Retention retention : declared()) {
				log.info("Retention: {} expires after {} days.",
						retention.collection(), retention.window().toDays());
			}
		}
		catch (RuntimeException ex) {
			log.warn("Retention could not be applied ({}). The server runs normally, but documents "
					+ "in {} will not expire until this succeeds.", ex.getMessage(),
					declared().stream().map(Retention::collection).toList());
		}
	}

	public void apply() {
		for (Retention retention : declared()) {
			Long existing = currentWindowSeconds(retention.collection());
			long wanted = retention.window().toSeconds();

			if (existing == null) {
				// The collection must exist first. Creating an index on a namespace that has never
				// been written is accepted and does nothing — no command reaches the server — so a
				// fresh database would report retention as applied and expire nothing. That is the
				// state every new deployment starts in, which is the one case worth getting right.
				if (!this.mongo.collectionExists(retention.collection())) {
					this.mongo.createCollection(retention.collection());
				}
				this.mongo.indexOps(retention.collection()).createIndex(
						new Index().on(RECORDED_AT, org.springframework.data.domain.Sort.Direction.ASC)
								.named(indexName(retention.collection()))
								.expire(retention.window()));
			}
			else if (existing != wanted) {
				// createIndex cannot change expireAfterSeconds — MongoDB rejects a same-named
				// index with different options (error 85, IndexOptionsConflict). collMod is the
				// documented way to retune a TTL in place, and it preserves the index rather than
				// dropping it, so no window is left unenforced mid-change.
				retune(retention.collection(), wanted);
			}
		}

		// The reads are by day (spendFor) and day+kind (countFor). Without this, every
		// get_usage_today call and every brief scans the full retention window — thousands of
		// documents to answer a question about one day. Idempotent: re-creating an identical
		// index is a no-op.
		this.mongo.indexOps(USAGE_EVENTS).createIndex(new Index()
				.on("day", org.springframework.data.domain.Sort.Direction.ASC)
				.on("kind", org.springframework.data.domain.Sort.Direction.ASC)
				.named(USAGE_EVENTS + "_day_kind"));
	}

	private Long currentWindowSeconds(String collection) {
		for (org.bson.Document index : this.mongo.getCollection(collection).listIndexes()) {
			if (indexName(collection).equals(index.getString("name"))) {
				Number seconds = index.get("expireAfterSeconds", Number.class);
				return seconds == null ? null : seconds.longValue();
			}
		}
		return null;
	}

	private void retune(String collection, long seconds) {
		this.mongo.executeCommand(new org.bson.Document("collMod", collection)
				.append("index", new org.bson.Document("name", indexName(collection))
						.append("expireAfterSeconds", seconds)));
	}

	static String indexName(String collection) {
		return collection + "_ttl";
	}

	/** One collection's retention window. */
	public record Retention(String collection, Duration window) {
	}
}
