package capital.scalable.agent;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

/**
 * The scaffolding every repository test against a real database repeats: connect, build a
 * repository from the real Spring Data factory, empty between tests, drop and close at the end.
 *
 * <p>Repositories are built from {@link MongoRepositoryFactory} deliberately — what is under test
 * includes what the framework does with the entity's annotations.
 *
 * <p>Note what that factory does <em>not</em> register: auditing callbacks. A test that needs
 * {@code @LastModifiedDate} filled belongs in a context test such as
 * {@code InstrumentAuditingTest}, not here.
 */
public final class MongoTestSupport {

	private MongoTestSupport() {
	}

	/** Fails rather than returning null: the container is required, not probed for. */
	public static Handle connectTo(String database) {
		MongoClient client = MongoClients.create(BaseIT.mongoConnectionString());
		return new Handle(client, new MongoTemplate(client, database));
	}

	public record Handle(MongoClient client, MongoTemplate template) implements AutoCloseable {

		public <T> T repository(Class<T> type) {
			return new MongoRepositoryFactory(this.template).getRepository(type);
		}

		/** Empties rather than drops: creating every collection and index again is what costs time. */
		public void emptyDatabase() {
			for (String collection : this.template.getCollectionNames()) {
				this.template.remove(new Query(), collection);
			}
		}

		/** Drops the throwaway database before closing, so nothing accumulates between runs. */
		@Override
		public void close() {
			this.template.getDb().drop();
			this.client.close();
		}
	}
}
