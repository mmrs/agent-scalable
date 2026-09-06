package capital.scalable.agent.chat.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.chat.entity.ChatAuditEntity;
import capital.scalable.agent.chat.repository.ChatAuditRepository;

/**
 * The full record of what was asked and what was answered.
 *
 * <p>Distinct from the log: the log carries truncated status lines so a tail is readable, this
 * carries the complete question and the complete reply. When an answer looks wrong, the log says a
 * question was answered and this says what was actually said.
 *
 * <p>Stored in the {@code chat_audit} collection, which expires on
 * {@code agent.chat.audit-retention}. It was a local file kept local as a privacy decision; that
 * window is what now bounds how long a real account's questions are held.
 *
 * <p>Never throws. A record that cannot be stored is a reason to lose the record, not the answer.
 */
@Slf4j
@RequiredArgsConstructor
public class ChatAuditService {

	/** One exchange, as the poller reports it. */
	public record Entry(String exchangeId, boolean authorised, String chatId, String question,
			String answer,
			String sessionMode, String error, String sessionId, Boolean degraded,
			long durationMillis,
			AnswerBackendService.Usage usage, List<String> refusals) {

		public Entry {
			refusals = Objects.isNull(refusals) ? List.of() : List.copyOf(refusals);
		}

		/** An exchange in which the CLI refused the model nothing. */
		public Entry(String exchangeId, boolean authorised, String chatId, String question,
				String answer, String sessionMode, String error, String sessionId, Boolean degraded,
				long durationMillis, AnswerBackendService.Usage usage) {
			this(exchangeId, authorised, chatId, question, answer, sessionMode, error, sessionId,
					degraded, durationMillis, usage, List.of());
		}
	}

	/** Who produced an exchange: the provider and model that actually ran, or neither. */
	public record Attribution(String backend, String model) {

		/** Nothing ran — a message the bridge refused before any model saw it. */
		public static final Attribution NONE = new Attribution(null, null);
	}

	private final ChatAuditRepository records;

	private final boolean enabled;

	private final boolean redacted;

	private final Clock clock;

	public void record(Entry entry, Attribution by) {
		if (!this.enabled) {
			return;
		}
		// Not CollectionUtils: usage() is a record wrapping a map, not a Collection.
		Map<String, Object> usage = Objects.nonNull(entry.usage()) && !entry.usage().isEmpty()
				? entry.usage().fields() : Map.of();
		ChatAuditEntity stored = new ChatAuditEntity(null, entry.exchangeId(),
				Instant.now(this.clock).truncatedTo(ChronoUnit.SECONDS), by.backend(), by.model(),
				this.redacted, entry.authorised(), entry.chatId(), entry.question(), entry.answer(),
				entry.sessionMode(), entry.error(), entry.sessionId(), entry.degraded(),
				entry.durationMillis(), usage, entry.refusals());

		try {
			this.records.append(stored);
		}
		catch (RuntimeException ex) {
			// An audit that has silently stopped recording is worse than one that is off, because
			// it still reads as a complete record.
			log.warn("Could not store the chat audit record: {}", ex.getMessage());
		}
	}
}
