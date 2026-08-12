package capital.scalable.agent.chat.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The transcript of what was asked and what was answered.
 *
 * <p>Its two obligations pull against each other, so both are tested: it must record the full
 * exchange, and it must never be the reason an answer fails to arrive.
 */
class ChatAuditServiceTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-09T10:15:30Z"),
			ZoneOffset.UTC);

	private static ChatAuditService.Entry entry() {
		return new ChatAuditService.Entry(true, "4242", "how am I doing?", "All quiet.", "READ-ONLY",
				true, null, 1234, new AnswerBackendService.Usage(Map.of("tokensIn", 900L)));
	}

	@Test
	@DisplayName("one JSON object per exchange, carrying the whole question and answer")
	void writesOneLinePerExchange(@TempDir Path directory) throws Exception {
		Path file = directory.resolve("nested").resolve("bot-audit.jsonl");
		ChatAuditService audit = new ChatAuditService(file, true, "claude", "haiku", true, CLOCK);

		audit.record(entry());
		audit.record(entry());

		assertThat(Files.readAllLines(file)).hasSize(2);
		assertThat(Files.readString(file))
				.contains("\"question\":\"how am I doing?\"")
				.contains("\"answer\":\"All quiet.\"")
				.contains("\"mode\":\"READ-ONLY\"")
				.contains("\"tokensIn\":900")
				.contains("2026-08-09T10:15:30");
	}

	@Test
	@DisplayName("an unauthorised message is recorded rather than silently dropped")
	void recordsUnauthorisedAttempts(@TempDir Path directory) throws Exception {
		Path file = directory.resolve("bot-audit.jsonl");
		new ChatAuditService(file, true, "claude", "haiku", true, CLOCK)
				.record(new ChatAuditService.Entry(false, "9999", "who are you?", null, null, false, null,
						0, AnswerBackendService.Usage.NONE));

		// The first sign a bot token has escaped. Discarding it quietly destroys the evidence.
		assertThat(Files.readString(file)).contains("\"authorised\":false").contains("9999");
	}

	@Test
	@DisplayName("switched off, it writes nothing at all")
	void offWritesNothing(@TempDir Path directory) {
		Path file = directory.resolve("bot-audit.jsonl");
		new ChatAuditService(file, false, "claude", "haiku", true, CLOCK).record(entry());

		assertThat(file).doesNotExist();
	}

	@Test
	@DisplayName("an unwritable file costs the record, never the answer")
	void unwritableFileDoesNotThrow(@TempDir Path directory) throws Exception {
		// A directory where the file should be: every write fails, and none of them may propagate.
		Path collision = directory.resolve("bot-audit.jsonl");
		Files.createDirectory(collision);
		ChatAuditService audit = new ChatAuditService(collision, true, "claude", "haiku", true, CLOCK);

		assertThatCode(() -> audit.record(entry())).doesNotThrowAnyException();
	}
}
