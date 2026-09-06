package capital.scalable.agent.chat.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.chat.entity.ChatAuditEntity;
import capital.scalable.agent.chat.repository.ChatAuditDocumentRepository;
import capital.scalable.agent.chat.repository.ChatAuditRepository;
import capital.scalable.agent.chat.repository.MongoChatAuditRepository;

import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The transcript of what was asked and what was answered, against the real store.
 *
 * <p>Its two obligations pull against each other, so both are tested: it must record the full
 * exchange, and it must never be the reason an answer fails to arrive.
 */
@DisplayName("chat audit")
class ChatAuditServiceTest extends MongoBackedIT {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-09T10:15:30Z"),
			ZoneOffset.UTC);

	/** The run every entry here came from. */
	private static final ChatAuditService.Attribution BY =
			new ChatAuditService.Attribution("claude", "haiku");

	private static ChatAuditService.Entry entry() {
		return new ChatAuditService.Entry("exchange-1", true, "4242", "how am I doing?", "All quiet.", "READ-ONLY",
				null, "session-1", false, 1234,
				new AnswerBackendService.Usage(Map.of("tokensIn", 900L)));
	}

	private ChatAuditDocumentRepository documents() {
		return new MongoRepositoryFactory(this.mongo)
				.getRepository(ChatAuditDocumentRepository.class);
	}

	private ChatAuditService auditTo(ChatAuditRepository records, boolean enabled) {
		return new ChatAuditService(records, enabled, true, CLOCK);
	}

	private ChatAuditService audit(boolean enabled) {
		return auditTo(new MongoChatAuditRepository(documents()), enabled);
	}

	@Test
	@DisplayName("one record per exchange, carrying the whole question and answer")
	void recordsOnePerExchange() {
		ChatAuditService audit = audit(true);

		audit.record(entry(), BY);
		audit.record(entry(), BY);

		List<ChatAuditEntity> stored = documents().findAll();
		assertThat(stored).hasSize(2);
		ChatAuditEntity first = stored.getFirst();
		assertThat(first.question()).isEqualTo("how am I doing?");
		assertThat(first.answer()).isEqualTo("All quiet.");
		assertThat(first.mode()).isEqualTo("READ-ONLY");
		assertThat(first.usage()).containsEntry("tokensIn", 900L);
		assertThat(first.at()).isEqualTo(Instant.parse("2026-08-09T10:15:30Z"));
		assertThat(first.backend()).isEqualTo("claude");
		assertThat(first.redacted()).isTrue();
	}

	@Test
	@DisplayName("an unauthorised message is recorded rather than silently dropped")
	void recordsUnauthorisedAttempts() {
		audit(true).record(new ChatAuditService.Entry("exchange-2", false, "9999", "who are you?", null, null,
				null, null, null, 0, AnswerBackendService.Usage.NONE),
				ChatAuditService.Attribution.NONE);

		// The first sign a bot token has escaped. Discarding it quietly destroys the evidence.
		ChatAuditEntity stored = documents().findAll().getFirst();
		assertThat(stored.authorised()).isFalse();
		assertThat(stored.chatId()).isEqualTo("9999");
		assertThat(stored.usage()).isEmpty();
	}

	@Test
	@DisplayName("switched off, it records nothing at all")
	void offRecordsNothing() {
		audit(false).record(entry(), BY);

		assertThat(documents().findAll()).isEmpty();
	}

	@Test
	@DisplayName("a store that throws costs the record, never the answer")
	void failingStoreDoesNotThrow() {
		ChatAuditService audit = auditTo(record -> {
			throw new IllegalStateException("no connection");
		}, true);

		assertThatCode(() -> audit.record(entry(), BY)).doesNotThrowAnyException();
	}
}
