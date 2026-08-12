package capital.scalable.agent.chat.repository;

import java.util.Date;
import java.util.Optional;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The stored offset against a real database.
 *
 * <p>The conversion to Spring Data must not change what is on disk: a document written by the
 * previous hand-rolled implementation — no {@code _class}, a plain {@code offset} and
 * {@code savedAt} — has to read back exactly as one written today, or an upgrade replays the
 * Telegram backlog once.
 */
@DisplayName("the chat offset in MongoDB")
class MongoChatOffsetRepositoryTest {

	private static final String DATABASE = "agent_chat_offset_test";

	private static MongoTestSupport.Handle mongo;

	private static MongoChatOffsetRepository offsets;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		if (mongo != null) {
			offsets = new MongoChatOffsetRepository(mongo.repository(ChatOffsetDocumentRepository.class));
		}
	}

	@AfterAll
	static void cleanUp() {
		if (mongo != null) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		assumeTrue(mongo != null, "no Docker — skipping");
		mongo.dropDatabase();
	}

	@Test
	@DisplayName("a fresh install reads zero, not a lost position")
	void freshInstallIsZero() {
		assertThat(offsets.read()).isEqualTo(Optional.of(0L));
	}

	@Test
	@DisplayName("what was written is what is read")
	void roundTrip() {
		offsets.write(884213L);
		assertThat(offsets.read()).isEqualTo(Optional.of(884213L));

		offsets.write(884214L);
		assertThat(offsets.read()).as("one document, replaced").isEqualTo(Optional.of(884214L));
		assertThat(mongo.template().getCollection("chat_offset").countDocuments()).isEqualTo(1);
	}

	@Test
	@DisplayName("a document written by the hand-rolled implementation reads back unchanged")
	void oldFormatStillReads() {
		// Exactly what the MongoOperations-based implementation wrote: no _class hint.
		mongo.template().getCollection("chat_offset").insertOne(new Document("_id", "telegram")
				.append("offset", 12345L).append("savedAt", new Date()));

		assertThat(offsets.read()).isEqualTo(Optional.of(12345L));
	}

	@Test
	@DisplayName("a corrupt offset is a lost position, not a zero")
	void corruptOffsetIsEmpty() {
		mongo.template().getCollection("chat_offset").insertOne(new Document("_id", "telegram")
				.append("offset", -7L));

		assertThat(offsets.read()).as("replaying the backlog is the failure this distinction "
				+ "prevents").isEmpty();
	}
}
