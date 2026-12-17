package capital.scalable.agent.migration;

import java.util.Date;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.chat.entity.ChatStateEntity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("M044 folds the chat's provider choice and conversation into one document")
class M044MergeChatStateTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("choice and conversation land on one document, the issuer renamed, the old collections not touched")
	void mergesBoth() {
		Date done = new Date(1_000_000L);
		this.mongo.getCollection(M044MergeChatState.PROVIDERS)
				.insertOne(new Document("_id", "42").append("provider", "antigravity"));
		this.mongo.getCollection(M044MergeChatState.CONVERSATIONS)
				.insertOne(new Document("_id", "42").append("resumeId", "r-1")
						.append("completedAt", done).append("redacted", true).append("provider", "claude"));

		new M044MergeChatState(this.mongo).apply();

		Document merged = this.mongo.getCollection(ChatStateEntity.COLLECTION).find().first();
		assertThat(this.mongo.getCollection(ChatStateEntity.COLLECTION).countDocuments()).isEqualTo(1);
		assertThat(merged.getString("provider")).isEqualTo("antigravity");
		assertThat(merged.getString("resumeId")).isEqualTo("r-1");
		assertThat(merged.getString("resumeProvider")).isEqualTo("claude");
		assertThat(merged.getBoolean("redacted")).isTrue();
		assertThat(merged.getDate("completedAt")).isEqualTo(done);
		assertThat(this.mongo.getCollection(M044MergeChatState.PROVIDERS).countDocuments()).isEqualTo(1);
		assertThat(this.mongo.getCollection(M044MergeChatState.CONVERSATIONS).countDocuments())
				.isEqualTo(1);
	}

	@Test
	@DisplayName("a conversation with no provider is not carried over, a lone choice is")
	void skipsUnattributed() {
		this.mongo.getCollection(M044MergeChatState.CONVERSATIONS)
				.insertOne(new Document("_id", "7").append("resumeId", "old"));
		this.mongo.getCollection(M044MergeChatState.PROVIDERS)
				.insertOne(new Document("_id", "8").append("provider", "claude"));

		new M044MergeChatState(this.mongo).apply();

		assertThat(this.mongo.getCollection(ChatStateEntity.COLLECTION)
				.countDocuments(new Document("_id", "7"))).isZero();
		assertThat(this.mongo.getCollection(ChatStateEntity.COLLECTION).find(new Document("_id", "8"))
				.first().getString("provider")).isEqualTo("claude");
	}

	@Test
	@DisplayName("a re-run keeps a choice made since")
	void rerunKeepsNewerChoice() {
		this.mongo.getCollection(M044MergeChatState.CONVERSATIONS).insertOne(new Document("_id", "42")
				.append("resumeId", "r-1").append("completedAt", new Date()).append("redacted", false)
				.append("provider", "claude"));
		this.mongo.getCollection(ChatStateEntity.COLLECTION)
				.insertOne(new Document("_id", "42").append("provider", "antigravity"));

		new M044MergeChatState(this.mongo).apply();

		assertThat(this.mongo.getCollection(ChatStateEntity.COLLECTION).find().first()
				.getString("provider")).isEqualTo("antigravity");
	}
}
