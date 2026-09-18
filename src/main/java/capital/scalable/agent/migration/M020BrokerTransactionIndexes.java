package capital.scalable.agent.migration;

import java.util.List;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import capital.scalable.agent.broker.entity.CachedTradeEntity;
import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.income.entity.CachedIncomeEntity;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.MongoPersistentEntityIndexResolver;

/**
 * Creates the indexes of the merged {@code broker_transactions} collection.
 *
 * <p>Not an {@code AbstractCreateIndex} subclass, which resolves for exactly one class: this
 * collection is described by two.
 *
 * <p>The trade record declares the ordering and enrichment indexes, the income record its own
 * stamp. Both must be asked, or the forgotten half becomes a scan that shows up only as latency.
 *
 * <p>Runs after {@code M019UnifyTransactionStore} on purpose: indexing an empty collection and then
 * filling it costs more than filling it and then indexing once.
 */
@Slf4j
@ChangeUnit(id = "brokerTransactionIndexes-020", order = "020", author = "system")
public class M020BrokerTransactionIndexes {

	/** Every entity mapping {@code broker_transactions}. A new kind adds its class here. */
	private static final List<Class<?>> MAPPED =
			List.of(CachedTradeEntity.class, CachedIncomeEntity.class);

	private final MongoTemplate mongo;

	public M020BrokerTransactionIndexes(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void createIndexes() {
		val resolver = new MongoPersistentEntityIndexResolver(
				this.mongo.getConverter().getMappingContext());
		val indexOps = this.mongo.indexOps(CachedTransaction.COLLECTION);
		for (Class<?> mapped : MAPPED) {
			resolver.resolveIndexFor(mapped).forEach(index -> {
				try {
					indexOps.createIndex(index);
				}
				catch (Exception ex) {
					log.error("Failed to create index declared by {}", mapped.getSimpleName(), ex);
					throw ex;
				}
			});
		}
		log.info("{} indexes ready: {}.", CachedTransaction.COLLECTION,
				indexOps.getIndexInfo().stream().map(info -> info.getName()).toList());
	}

	@RollbackExecution
	public void rollback() {
		// Left in place. An index is derivable from the entity and costs nothing to keep, and
		// dropping one the previous build also declares would slow the very rollback it is part of.
	}
}
