package capital.scalable.agent.chat.repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.chat.entity.ChatAuditEntity;

import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The transcript against a real database: what was asked has to come back out as it went in.
 */
@DisplayName("chat audit in MongoDB")
class MongoChatAuditRepositoryTest extends MongoBackedIT {

	private static ChatAuditEntity record(String question) {
		return new ChatAuditEntity(null, "exchange-1", Instant.parse("2026-08-09T10:15:30Z"), "claude", "haiku",
				true, true, "4242", question, "All quiet.", "READ-ONLY", null, "session-1", null, 1234,
				Map.of("tokensIn", 900L, "costUsd", 0.0123), java.util.List.of());
	}

	private ChatAuditDocumentRepository documents() {
		return new MongoRepositoryFactory(this.mongo)
				.getRepository(ChatAuditDocumentRepository.class);
	}

	@Test
	@DisplayName("an appended exchange survives the round trip, usage map included")
	void roundTrips() {
		new MongoChatAuditRepository(documents()).append(record("how am I doing?"));

		List<ChatAuditEntity> stored = documents().findAll();
		assertThat(stored).hasSize(1);
		ChatAuditEntity found = stored.getFirst();
		assertThat(found.question()).isEqualTo("how am I doing?");
		assertThat(found.answer()).isEqualTo("All quiet.");
		assertThat(found.mode()).isEqualTo("READ-ONLY");
		assertThat(found.at()).isEqualTo(Instant.parse("2026-08-09T10:15:30Z"));
		assertThat(found.usage()).containsEntry("tokensIn", 900L).containsEntry("costUsd", 0.0123);
		// Generated on write, since every record carries a null id in.
		assertThat(found.id()).isNotNull();
	}

	@Test
	@DisplayName("records accumulate rather than overwriting each other")
	void appendsRatherThanReplaces() {
		MongoChatAuditRepository records = new MongoChatAuditRepository(documents());

		records.append(record("first"));
		records.append(record("second"));

		// Same null id on both: an insert that reused it would leave one document, not two.
		assertThat(documents().findAll()).extracting(ChatAuditEntity::question)
				.containsExactlyInAnyOrder("first", "second");
	}
}
