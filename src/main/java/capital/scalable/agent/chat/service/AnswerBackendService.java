package capital.scalable.agent.chat.service;

import java.util.Map;
import java.util.Objects;

import capital.scalable.agent.chat.exception.BackendException;

/**
 * The brain behind a chat reply: one question in, one answer out.
 *
 * <p>Deliberately the narrowest interface that can be useful. A backend answers; it does not read
 * the portfolio, format a message, decide who may ask, or know that Telegram exists. Every figure
 * in an answer still comes from the agent's own tools, never from the model's memory.
 */
public interface AnswerBackendService {

	/** What one answer cost, for the audit log. Empty when the backend cannot say. */
	record Usage(Map<String, Object> fields) {

		public static final Usage NONE = new Usage(Map.of());

		public Usage {
			fields = Objects.isNull(fields) ? Map.of() : Map.copyOf(fields);
		}

		public boolean isEmpty() {
			return this.fields.isEmpty();
		}
	}

	/**
	 * An answer, what producing it cost, and the conversation it continues.
	 *
	 * <p>Deliberately no shorter constructor: an answer without an id ends the conversation, and
	 * that must be a written decision at every construction site, never a default.
	 *
	 * @param resumeId how to resume this conversation, or null when the backend cannot say —
	 *     an answer without an id simply starts no conversation
	 * @param degraded true when a resume was refused and this is the fresh fallback — the reply
	 *     stays silent about it, so the audit record is where the lost context is visible
	 */
	record Answer(String text, Usage usage, String resumeId, boolean degraded) {
	}

	/**
	 * @param resumeId the conversation to continue, or null to start fresh. A resume that
	 *     fails is the backend's to degrade: it answers the question in a fresh session rather
	 *     than surfacing the failure
	 * @throws BackendException when no answer could be produced; the caller turns this into a
	 *     message to the user rather than a silence
	 */
	Answer answer(String question, String resumeId);
}
