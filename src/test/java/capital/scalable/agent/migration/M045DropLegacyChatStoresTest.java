package capital.scalable.agent.migration;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.chat.entity.ChatStateEntity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("M045 drops the two legacy chat collections and leaves chat_state")
class M045DropLegacyChatStoresTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("the old collections go; the merged state stays")
	void dropsOnlyTheLegacy() {
		this.mongo.getCollection(M044MergeChatState.PROVIDERS).insertOne(new Document("_id", "1"));
		this.mongo.getCollection(M044MergeChatState.CONVERSATIONS).insertOne(new Document("_id", "1"));
		this.mongo.getCollection(ChatStateEntity.COLLECTION).insertOne(new Document("_id", "1"));

		new M045DropLegacyChatStores(this.mongo).apply();

		assertThat(this.mongo.collectionExists(M044MergeChatState.PROVIDERS)).isFalse();
		assertThat(this.mongo.collectionExists(M044MergeChatState.CONVERSATIONS)).isFalse();
		assertThat(this.mongo.getCollection(ChatStateEntity.COLLECTION).countDocuments()).isEqualTo(1);
	}

	@Test
	@DisplayName("a fresh install with neither collection is not an error")
	void absentIsFine() {
		new M045DropLegacyChatStores(this.mongo).apply();

		assertThat(this.mongo.collectionExists(M044MergeChatState.PROVIDERS)).isFalse();
	}
}
