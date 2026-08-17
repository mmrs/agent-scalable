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

	/** An answer, and what producing it cost. */
	record Answer(String text, Usage usage) {
	}

	/**
	 * @throws BackendException when no answer could be produced; the caller turns this into a
	 *     message to the user rather than a silence
	 */
	Answer answer(String question);
}
