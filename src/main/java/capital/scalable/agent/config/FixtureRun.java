package capital.scalable.agent.config;

import org.springframework.util.StringUtils;

/**
 * The one definition of "this run reads fixtures".
 *
 * <p>Shared because the consequence is a safety rule enforced in several places at once: a
 * fixture run must never persist — not state, not offsets, not migrations. Each domain's
 * configuration gates on this same predicate, so the rule cannot drift between them.
 */
public final class FixtureRun {

	private FixtureRun() {
	}

	/** True when the broker is reading recorded envelopes rather than talking to Scalable. */
	public static boolean isFixtureRun(String fixtures) {
		return StringUtils.hasText(fixtures);
	}
}
