package capital.scalable.agent.chat.repository;

import java.time.Instant;
import java.util.Objects;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.chat.entity.ChatStateEntity;
import capital.scalable.agent.chat.repository.ChatConversationRepository.Conversation;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The resumable conversation against a real database.
 *
 * <p>The pins that matter: absence and a half-written document both read as "no conversation",
 * because that state is always safe to degrade to — and each chat has exactly one document,
 * replaced in place, so an old conversation cannot linger beside a new one.
 */
@DisplayName("the chat conversation pointer in MongoDB")
class MongoChatConversationRepositoryTest {

	private static final String DATABASE = "agent_chat_conversation_test";

	private static final String CHAT = "4242";

	private static MongoTestSupport.Handle mongo;

	private static MongoChatConversationRepository conversations;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		conversations = new MongoChatConversationRepository(
				mongo.repository(ChatStateDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}

	@Test
	@DisplayName("no stored document means no conversation")
	void absentMeansNoConversation() {
		assertThat(conversations.read(CHAT)).isEmpty();
	}

	@Test
	@DisplayName("a conversation survives the round trip")
	void roundTrip() {
		Conversation stored = new Conversation("resume-1234",
				Instant.parse("2026-08-18T15:00:00Z"), true, "claude");
		conversations.write(CHAT, stored);

		assertThat(conversations.read(CHAT)).contains(stored);
	}

	@Test
	@DisplayName("writing the next conversation replaces the previous one in place")
	void replacesInPlace() {
		conversations.write(CHAT,
				new Conversation("resume-old", Instant.parse("2026-08-18T10:00:00Z"), false, "claude"));
		conversations.write(CHAT,
				new Conversation("resume-new", Instant.parse("2026-08-18T15:00:00Z"), false, "claude"));

		assertThat(mongo.template().getCollection(ChatStateEntity.COLLECTION)
				.countDocuments()).isEqualTo(1);
		assertThat(conversations.read(CHAT).orElseThrow().resumeId()).isEqualTo("resume-new");
	}

	@Test
	@DisplayName("conversations are per chat — another chat reads nothing")
	void keyedByChat() {
		conversations.write(CHAT,
				new Conversation("resume-1234", Instant.parse("2026-08-18T15:00:00Z"), false, "claude"));

		assertThat(conversations.read("9999")).isEmpty();
	}

	@Test
	@DisplayName("clearing forgets the conversation")
	void clearForgets() {
		conversations.write(CHAT,
				new Conversation("resume-dead", Instant.parse("2026-08-18T15:00:00Z"), false, "claude"));
		conversations.clear(CHAT);

		assertThat(conversations.read(CHAT)).isEmpty();
	}

	@Test
	@DisplayName("clearing the conversation leaves the chat's provider choice standing")
	void clearKeepsTheProviderChoice() {
		new MongoChatProviderRepository(mongo.repository(ChatStateDocumentRepository.class))
				.write(CHAT, "antigravity");
		conversations.write(CHAT,
				new Conversation("resume-dead", Instant.parse("2026-08-18T15:00:00Z"), false, "claude"));
		conversations.clear(CHAT);

		assertThat(conversations.read(CHAT)).isEmpty();
		assertThat(new MongoChatProviderRepository(mongo.repository(ChatStateDocumentRepository.class))
				.read(CHAT)).contains("antigravity");
	}

	@Test
	@DisplayName("choosing a provider leaves the stored conversation standing")
	void choosingKeepsTheConversation() {
		Conversation stored = new Conversation("resume-1", Instant.parse("2026-08-18T15:00:00Z"),
				false, "claude");
		conversations.write(CHAT, stored);
		new MongoChatProviderRepository(mongo.repository(ChatStateDocumentRepository.class))
				.write(CHAT, "antigravity");

		assertThat(conversations.read(CHAT)).contains(stored);
		assertThat(mongo.template().getCollection(ChatStateEntity.COLLECTION).countDocuments())
				.isEqualTo(1);
	}

	@Test
	@DisplayName("a half-written document degrades to no conversation")
	void partialDocumentMeansNoConversation() {
		mongo.template().getCollection(ChatStateEntity.COLLECTION).insertOne(
				new Document("_id", CHAT).append("resumeId", "resume-torn"));

		assertThat(conversations.read(CHAT)).isEmpty();
	}

	@Test
	@DisplayName("a document naming no provider is unresumable — it cannot be shown safe to present")
	void unattributedDocumentMeansNoConversation() {
		mongo.template().getCollection(ChatStateEntity.COLLECTION).insertOne(
				new Document("_id", CHAT).append("resumeId", "resume-old")
						.append("completedAt", java.util.Date.from(Instant.parse("2026-08-18T15:00:00Z")))
						.append("redacted", false));

		assertThat(conversations.read(CHAT)).isEmpty();
	}
}
