package capital.scalable.agent.schedule.model;

import java.math.BigDecimal;

import capital.scalable.agent.engine.model.RunEvidence;
import capital.scalable.agent.engine.model.Verdict;

/**
 * A verdict together with the context an alert needs to say how far it moved.
 *
 * <p>The verdict alone cannot: it describes the position now, while the message describes a change —
 * the reading at the last alert, and whether this price is a running high or low. Both live in the
 * cycle rather than the engine, so they travel with the verdict instead of being fetched later.
 *
 * @param previousPercent the reading when this instrument last spoke, or null on a first alert
 */
public record Announcement(Verdict verdict, BigDecimal previousPercent, boolean newHigh,
		boolean newLow, RunEvidence runEvidence) {

	/** Without history — an entry alert or a sample, where no streak exists yet. */
	public Announcement(Verdict verdict, BigDecimal previousPercent, boolean newHigh,
			boolean newLow) {
		this(verdict, previousPercent, newHigh, newLow, null);
	}

	public static Announcement of(Verdict verdict) {
		return new Announcement(verdict, null, false, false);
	}
}
