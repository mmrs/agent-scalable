package capital.scalable.agent.migrations;

import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.MongoPersistentEntityIndexResolver;

/**
 * Base for index migrations, the salesforce-mediator template exactly: the indexes are declared
 * on the entity ({@code @Indexed}, {@code @CompoundIndex}), and a migration <em>applies</em>
 * them by resolving those annotations — so the declaration has one home and the changelog
 * records when it reached the database. A concrete {@code M00N} migration names only its
 * entity class.
 */
@Slf4j
@RequiredArgsConstructor
public abstract class AbstractCreateIndex<T> {

	protected final MongoTemplate mongoTemplate;

	protected abstract Class<T> getDocumentClass();

	@Execution
	public void changeSet() {
		val mappingContext = this.mongoTemplate.getConverter().getMappingContext();
		val resolver = new MongoPersistentEntityIndexResolver(mappingContext);
		val indexOps = this.mongoTemplate.indexOps(getDocumentClass());

		resolver.resolveIndexFor(getDocumentClass()).forEach(indexDefinition -> {
			try {
				indexOps.createIndex(indexDefinition);
			}
			catch (Exception ex) {
				log.error("Failed to create index for class {}",
						getDocumentClass().getSimpleName(), ex);
				throw ex;
			}
		});
	}

	@RollbackExecution
	public void rollback() {
		// do nothing
	}
}
