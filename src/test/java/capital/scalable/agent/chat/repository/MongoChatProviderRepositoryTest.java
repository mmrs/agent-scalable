package capital.scalable.agent.chat.repository;

import java.util.Objects;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.chat.entity.ChatProviderEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The chat's provider choice against a real database: absent means the default, a later choice
 * replaces the earlier in place, and a blank document reads as no choice at all.
 */
@DisplayName("the chat provider choice in MongoDB")
class MongoChatProviderRepositoryTest {

	private static final String DATABASE = "agent_chat_provider_test";

	private static final String CHAT = "4242";

	private static MongoTestSupport.Handle mongo;

	private static MongoChatProviderRepository selections;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		selections = new MongoChatProviderRepository(
				mongo.repository(ChatProviderDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.dropDatabase();
	}

	@Test
	@DisplayName("no stored document means no choice")
	void absentMeansNoChoice() {
		assertThat(selections.read(CHAT)).isEmpty();
	}

	@Test
	@DisplayName("a choice survives the round trip and replaces the previous one in place")
	void roundTripReplacesInPlace() {
		selections.write(CHAT, "claude");
		selections.write(CHAT, "antigravity");

		assertThat(selections.read(CHAT)).contains("antigravity");
		assertThat(mongo.template().getCollection(ChatProviderEntity.COLLECTION).countDocuments())
				.isEqualTo(1);
	}

	@Test
	@DisplayName("choices are per chat — another chat reads nothing")
	void keyedByChat() {
		selections.write(CHAT, "antigravity");

		assertThat(selections.read("9999")).isEmpty();
	}

	@Test
	@DisplayName("a document without a name reads as no choice")
	void blankDocumentMeansNoChoice() {
		mongo.template().getCollection(ChatProviderEntity.COLLECTION)
				.insertOne(new Document("_id", CHAT).append("provider", ""));

		assertThat(selections.read(CHAT)).isEmpty();
	}
}
