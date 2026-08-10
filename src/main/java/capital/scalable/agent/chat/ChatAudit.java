package capital.scalable.agent.chat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

import tools.jackson.databind.ObjectMapper;

/**
 * The full record of what was asked and what was answered, one JSON object per line.
 *
 * <p>Distinct from the log: the log carries truncated status lines so a tail is readable, this
 * carries the complete question and the complete reply. When an answer looks wrong, the log says a
 * question was answered and this says what was actually said.
 *
 * <p>A local file, deliberately. Everything else the agent stores moved to a database so a second
 * machine can resume from it, but a transcript of questions about a real brokerage account has no
 * portability argument behind it — and writing it to a hosted cluster would change what leaves the
 * machine without changing anything the user gets.
 *
 * <p>Never throws. An unwritable audit file is a reason to lose the record, not the answer.
 */
public class ChatAudit {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ChatAudit.class);

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** One exchange, as it is recorded. */
	public record Entry(boolean authorised, String chatId, String question, String answer,
			String sessionMode, boolean delivered, String error, long durationMillis,
			AnswerBackend.Usage usage) {
	}

	private final Path file;

	private final boolean enabled;

	private final String backend;

	private final String model;

	private final boolean redacted;

	private final Clock clock;

	public ChatAudit(Path file, boolean enabled, String backend, String model, boolean redacted,
			Clock clock) {
		this.file = file;
		this.enabled = enabled;
		this.backend = backend;
		this.model = model;
		this.redacted = redacted;
		this.clock = clock;
	}

	public void record(Entry entry) {
		if (!this.enabled) {
			return;
		}
		Map<String, Object> record = new LinkedHashMap<>();
		record.put("at", LocalDateTime.now(this.clock).truncatedTo(ChronoUnit.SECONDS).toString());
		record.put("backend", this.backend);
		record.put("model", this.model);
		record.put("redacted", this.redacted);
		record.put("authorised", entry.authorised());
		record.put("chat", entry.chatId());
		record.put("question", entry.question());
		record.put("answer", entry.answer());
		record.put("mode", entry.sessionMode());
		record.put("delivered", entry.delivered());
		record.put("error", entry.error());
		record.put("durationMs", entry.durationMillis());
		if (entry.usage() != null && !entry.usage().isEmpty()) {
			record.put("usage", entry.usage().fields());
		}

		try {
			Path parent = this.file.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Files.writeString(this.file, MAPPER.writeValueAsString(record) + "\n",
					StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
		catch (IOException | RuntimeException ex) {
			// Reported once per failure rather than swallowed: an audit that has silently stopped
			// writing is worse than one that is off, because it still reads as a complete record.
			log.warn("Could not write the chat audit record: {}", ex.getMessage());
		}
	}
}
