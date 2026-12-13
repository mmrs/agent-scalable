package capital.scalable.agent.chat.service;

import java.util.List;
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
	 * @param refusals the tools the CLI refused the model out of band, by name. A run that
	 *     completed with one is an answer with a hole in it; the caller says where
	 */
	record Answer(String text, Usage usage, String resumeId, boolean degraded,
			List<String> refusals) {

		public Answer {
			refusals = Objects.isNull(refusals) ? List.of() : List.copyOf(refusals);
		}

		/** An answer the CLI completed without refusing anything. */
		public Answer(String text, Usage usage, String resumeId, boolean degraded) {
			this(text, usage, resumeId, degraded, List.of());
		}
	}

	/** How a backend's CLI reports a tool it refused the model. */
	enum RefusalSignal {

		/** A structured field in the output envelope — the only form a caller can rely on. */
		ENVELOPE,

		/** Prose on stderr, matched by the backend's own parser. */
		STDERR,

		/** Nowhere: a refused run is indistinguishable from a clean one. Not startable. */
		NONE
	}

	/**
	 * What a backend can do, declared rather than inferred.
	 *
	 * <p>An ability a backend lacks is stated wherever it would otherwise be assumed — an
	 * inactive conversation window, a cost shown as unavailable — never simulated.
	 *
	 * @param resumes whether a prior conversation can be continued by id
	 * @param reportsCost whether a run reports what it cost in money, not only in tokens
	 * @param refusals how a refused tool call reaches the caller
	 */
	record Capabilities(boolean resumes, boolean reportsCost, RefusalSignal refusals) {
	}

	/**
	 * The backend's declared abilities.
	 *
	 * <p>The default is the full set: a backend that lacks any of them must say so by
	 * overriding this, since every caller reads it as permission to assume.
	 */
	default Capabilities capabilities() {
		return new Capabilities(true, true, RefusalSignal.ENVELOPE);
	}

	/**
	 * @param resumeId the conversation to continue, or null to start fresh. A resume that
	 *     fails is the backend's to degrade: it answers the question in a fresh session rather
	 *     than surfacing the failure
	 * @throws BackendException when no answer could be produced; the caller turns this into a
	 *     message to the user rather than a silence
	 */
	Answer answer(String question, String resumeId);

	/**
	 * What a caller runs differently from the provider's configured chat: another model, another
	 * reasoning effort. Null or blank keeps the configured one.
	 *
	 * @param effort {@code low}, {@code medium}, {@code high} or {@code xhigh}
	 */
	record Overrides(String model, String effort) {

		public static final Overrides NONE = new Overrides(null, null);

		public boolean isEmpty() {
			return blank(this.model) && blank(this.effort);
		}

		private static boolean blank(String text) {
			return Objects.isNull(text) || text.isBlank();
		}
	}

	/** The same, with the overrides given. */
	default Answer answer(String question, String resumeId, Overrides overrides) {
		if (Objects.isNull(overrides) || overrides.isEmpty()) {
			return answer(question, resumeId);
		}
		throw new BackendException("this backend cannot override its model or effort");
	}
}
