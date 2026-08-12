package capital.scalable.agent;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

/**
 * The scaffolding every repository test against a real database repeats: connect, build a
 * repository from the real Spring Data factory, drop between tests, drop and close at the end.
 *
 * <p>Repositories are built from {@link MongoRepositoryFactory} deliberately — what is under test
 * includes what the framework does with the entity's annotations. Note what that factory does
 * <em>not</em> register: auditing callbacks. A test that needs {@code @LastModifiedDate} filled
 * belongs in a context test such as {@code InstrumentAuditingTest}, not here.
 */
public final class MongoTestSupport {

	private MongoTestSupport() {
	}

	/** Null when no database is reachable; callers keep their {@code assumeTrue} gate. */
	public static Handle connectTo(String database) {
		if (!BaseIT.mongoAvailable()) {
			return null;
		}
		MongoClient client = MongoClients.create(BaseIT.mongoConnectionString());
		return new Handle(client, new MongoTemplate(client, database));
	}

	public record Handle(MongoClient client, MongoTemplate template) implements AutoCloseable {

		public <T> T repository(Class<T> type) {
			return new MongoRepositoryFactory(this.template).getRepository(type);
		}

		public void dropDatabase() {
			this.template.getDb().drop();
		}

		/** Drops the throwaway database before closing, so nothing accumulates between runs. */
		@Override
		public void close() {
			dropDatabase();
			this.client.close();
		}
	}
}
