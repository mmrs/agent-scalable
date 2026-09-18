package capital.scalable.agent.migration;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;

import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.broker.entity.TransactionType;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Folds {@code trade_history} and {@code income_history} into one {@code broker_transactions}.
 *
 * <p>One broker feed was split across two collections, each with its own entity, repository pair
 * and dedup path — and a third was about to be built for cash.
 *
 * <p>Copied, not moved. {@code type} is stamped so queries need no {@code _class}, and a trade's
 * {@code executedAt} becomes {@code occurredAt}: the surviving name must fit a deposit too.
 *
 * <p><strong>The sources are left in place, untouched.</strong> That is what makes rollback a jar
 * swap rather than a restore: the previous build still reads them.
 *
 * <p>Dropping them is a later change, once this store has run against the real account.
 *
 * <p>Idempotent by construction — every write is an upsert on the broker's transaction id, so an
 * abandoned pass is completed by the next one rather than duplicated.
 */
@Slf4j
@ChangeUnit(id = "unifyTransactionStore-019", order = "019", author = "system")
public class M019UnifyTransactionStore {

	private static final String TRADES = "trade_history";

	private static final String INCOME = "income_history";

	/** What the extractors write when the feed gives a row no id. Not an identity. */
	private static final String NO_ID = "?";

	/**
	 * The kinds this unit copied out of {@code income_history}.
	 *
	 * <p>Spelled out rather than read from {@code IncomeKind}: a rollback has to remove exactly
	 * what the forward pass wrote, and that enum may have gained a value since.
	 */
	private static final List<String> INCOME_KINDS =
			List.of("DISTRIBUTION", "INTEREST", "TAX", "TAX_RETURN");

	private final MongoTemplate mongo;

	public M019UnifyTransactionStore(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void unify() {
		long trades = copy(TRADES, TransactionType.SECURITY, true);
		long income = copy(INCOME, TransactionType.CASH, false);

		long expected = this.mongo.getCollection(TRADES).countDocuments()
				+ this.mongo.getCollection(INCOME).countDocuments();
		long actual = this.mongo.getCollection(CachedTransaction.COLLECTION).countDocuments();

		// Counted, not assumed. A short copy leaves a store that reports plausible figures over
		// fewer rows than it should have — the P&L would total, and total wrong. Failing the launch
		// is the only outcome that cannot be mistaken for success.
		if (actual != expected) {
			throw new IllegalStateException(
					"M019 copied %d document(s) into %s but the sources hold %d; refusing to "
							.formatted(actual, CachedTransaction.COLLECTION, expected)
							+ "leave a partial store. The source collections are untouched.");
		}
		log.info("M019 unified {} trade(s) and {} income record(s) into {}: {} document(s).",
				trades, income, CachedTransaction.COLLECTION, actual);
	}

	/**
	 * Copies one source, stamping {@code type} and renaming the timestamp where it differs.
	 *
	 * <p>Ids are checked before anything is written. The broker's id is unique across its feed, so
	 * a collision between sources means the data is wrong, not the merge.
	 *
	 * <p>Letting one source overwrite the other would lose a row while the counts still balanced.
	 */
	private long copy(String source, TransactionType type, boolean renameTimestamp) {
		Set<String> seen = new HashSet<>();
		for (Document existing : this.mongo.getCollection(CachedTransaction.COLLECTION)
				.find().projection(new Document("_id", 1))) {
			seen.add(existing.getString("_id"));
		}

		List<Document> batch = new ArrayList<>();
		List<String> collisions = new ArrayList<>();
		int unidentified = 0;
		for (Document row : this.mongo.getCollection(source).find()) {
			Document copy = new Document(row);
			copy.put("type", type.name());
			if (renameTimestamp && copy.containsKey("executedAt")) {
				copy.put("occurredAt", copy.remove("executedAt"));
			}
			// Dropped because nothing reads it: `type` is the discriminator, and a document
			// without this field reads back through the entity — which SchemaChangelogTest and
			// M019UnifyTransactionStoreTest both assert.
			//
			// Not because it would be wrong to keep. The stored value names the same class, which
			// still maps — only its collection moved. Spring Data writes it again on the next
			// save, so the store converges on having it either way.
			copy.remove("_class");

			String id = copy.getString("_id");
			// "?" is the sentinel every extractor writes for a feed row that carried no id, so it
			// is the one value that legitimately appears in both sources — and it is not an
			// identity: whatever sits there already stood for an unknown number of records.
			//
			// Aborting on it would fail the launch of a migration that must run exactly once, over
			// a document that was degenerate before this change existed.
			if (NO_ID.equals(id)) {
				unidentified++;
				batch.add(copy);
				continue;
			}
			if (!seen.add(id) && !alreadyCopiedFrom(id, type)) {
				collisions.add(id);
			}
			batch.add(copy);
		}

		if (!collisions.isEmpty()) {
			throw new IllegalStateException(
					"M019 found %d transaction id(s) in both sources, first %s; refusing to let one "
							.formatted(collisions.size(), collisions.getFirst())
							+ "overwrite the other.");
		}

		long written = 0;
		for (Document copy : batch) {
			this.mongo.getCollection(CachedTransaction.COLLECTION).replaceOne(
					new Document("_id", copy.getString("_id")), copy,
					new com.mongodb.client.model.ReplaceOptions().upsert(true));
			written++;
		}
		if (unidentified > 0) {
			log.warn("M019 copied {} row(s) from {} with no broker id ({}); they share one "
					+ "document and always did.", unidentified, source, NO_ID);
		}
		log.info("M019 copied {} row(s) from {} as {}.", written, source, type);
		return written;
	}

	/** Whether an id already in the target came from this same source on an earlier, abandoned pass. */
	private boolean alreadyCopiedFrom(String id, TransactionType type) {
		Document held = this.mongo.getCollection(CachedTransaction.COLLECTION)
				.find(new Document("_id", id)).projection(new Document("type", 1)).first();
		return Objects.nonNull(held) && type.name().equals(held.getString("type"));
	}

	/**
	 * Removes what this change unit copied, and only that.
	 *
	 * <p>Not {@code deleteMany({})}. Cash movements live in {@code broker_transactions} and nowhere
	 * else — no source holds them — so emptying the collection destroys them with nothing to replay
	 * from but a manual backfill.
	 *
	 * <p>What this copied is recoverable by definition: the sources still hold it.
	 */
	@RollbackExecution
	public void rollback() {
		Document copied = new Document("type",
				new Document("$in", List.of(TransactionType.SECURITY.name())));
		long trades = this.mongo.getCollection(CachedTransaction.COLLECTION)
				.deleteMany(copied).getDeletedCount();
		long income = this.mongo.getCollection(CachedTransaction.COLLECTION)
				.deleteMany(new Document("type", TransactionType.CASH.name())
						.append("kind", new Document("$in", INCOME_KINDS)))
				.getDeletedCount();
		log.info("M019 rolled back: {} trade(s) and {} income record(s) removed from {}; "
				+ "{} and {} untouched, cash movements kept.",
				trades, income, CachedTransaction.COLLECTION, TRADES, INCOME);
	}
}
