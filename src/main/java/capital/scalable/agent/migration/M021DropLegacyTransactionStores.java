package capital.scalable.agent.migration;

import java.util.List;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.entity.CachedTransaction;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Drops {@code trade_history} and {@code income_history}, which nothing has read since M019.
 *
 * <p>They were left in place so a rollback stayed a jar swap: the previous build read them and
 * had never heard of {@code broker_transactions}.
 *
 * <p>That window closes here, deliberately. From this point a rollback to a pre-merge jar finds
 * no history, cold-rebuilds from the broker, and loses the stored enrichment.
 *
 * <p>Refuses unless the merged store holds at least what the sources do. The check is the whole
 * value of doing this as a change unit rather than a hand-run drop: it cannot run against a store
 * the migration half-filled.
 */
@Slf4j
@ChangeUnit(id = "dropLegacyTransactionStores-021", order = "021", author = "system")
public class M021DropLegacyTransactionStores {

	private static final List<String> LEGACY = List.of("trade_history", "income_history");

	private final MongoTemplate mongo;

	public M021DropLegacyTransactionStores(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void drop() {
		long legacy = LEGACY.stream()
				.mapToLong(name -> this.mongo.getCollection(name).countDocuments())
				.sum();
		long merged = this.mongo.getCollection(CachedTransaction.COLLECTION).countDocuments();

		// Counted, not assumed. Dropping the sources while the target is short would destroy the
		// only copy of whatever did not make it across, and the shortfall reads as ordinary data.
		if (merged < legacy) {
			throw new IllegalStateException(
					"M021 refuses: %s holds %d document(s), the legacy stores %d. Nothing is "
							.formatted(CachedTransaction.COLLECTION, merged, legacy)
							+ "dropped until the merged store holds at least what they do.");
		}

		for (String name : LEGACY) {
			long held = this.mongo.getCollection(name).countDocuments();
			this.mongo.getCollection(name).drop();
			log.info("M021 dropped {} ({} document(s)); {} holds {}.",
					name, held, CachedTransaction.COLLECTION, merged);
		}
	}

	/**
	 * Nothing. The documents are gone and this cannot invent them.
	 *
	 * <p>Stated rather than left to look like an oversight: recovery is a restore from backup, or
	 * a cold rebuild from the broker plus the enrichment calls to re-fetch what it carried.
	 */
	@RollbackExecution
	public void rollback() {
		log.warn("M021 cannot be rolled back: {} were dropped and only a restore or a cold "
				+ "rebuild brings them back.", LEGACY);
	}

	/** Exposed so a test can assert the guard without reaching into the collection names. */
	static List<String> legacyCollections() {
		return LEGACY;
	}
}
