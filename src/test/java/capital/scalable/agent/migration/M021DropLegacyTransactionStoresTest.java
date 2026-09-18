package capital.scalable.agent.migration;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.broker.entity.CachedTransaction;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The guard is the point: a hand-run drop has none. */
@DisplayName("M021 drops the legacy stores only once the merged one holds them")
class M021DropLegacyTransactionStoresTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("drops both once the merged store holds at least what they do")
	void dropsWhenTheMergedStoreIsComplete() {
		seed("trade_history", 2);
		seed("income_history", 1);
		seed(CachedTransaction.COLLECTION, 3);

		new M021DropLegacyTransactionStores(this.mongo).drop();

		assertThat(this.mongo.getDb().listCollectionNames())
				.doesNotContain("trade_history", "income_history")
				.contains(CachedTransaction.COLLECTION);
	}

	@Test
	@DisplayName("refuses while the merged store holds less, rather than destroying the only copy")
	void refusesWhenTheMergedStoreIsShort() {
		seed("trade_history", 5);
		seed("income_history", 2);
		seed(CachedTransaction.COLLECTION, 6);

		assertThatThrownBy(() -> new M021DropLegacyTransactionStores(this.mongo).drop())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("refuses");

		assertThat(this.mongo.getCollection("trade_history").countDocuments()).isEqualTo(5);
		assertThat(this.mongo.getCollection("income_history").countDocuments()).isEqualTo(2);
	}

	private void seed(String collection, int documents) {
		for (int i = 0; i < documents; i++) {
			this.mongo.getCollection(collection)
					.insertOne(new Document("_id", collection + "-" + i));
		}
	}

	/** Named so the guard's own list cannot drift from what the test drops. */
	@Test
	@DisplayName("the legacy list is exactly the two collections M019 read from")
	void theLegacyListIsTheTwoSources() {
		assertThat(M021DropLegacyTransactionStores.legacyCollections())
				.containsExactly("trade_history", "income_history");
	}
}
