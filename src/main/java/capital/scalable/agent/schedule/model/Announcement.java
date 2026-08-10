package capital.scalable.agent.schedule.model;

import java.math.BigDecimal;

import capital.scalable.agent.engine.model.Verdict;

/**
 * A verdict together with the context an alert needs to say how far it moved.
 *
 * <p>The verdict alone cannot: it describes the position now, while the message describes a change
 * — the reading at the last alert, and whether this price is a running high or low. Both live in
 * the cycle rather than the engine, the first in the alert state before the gate updates it and the
 * second in the extreme tracker, so they travel with the verdict instead of being fetched later by
 * something that would have to know where they are kept.
 *
 * @param previousPercent the reading when this instrument last spoke, or null on a first alert
 */
public record Announcement(Verdict verdict, BigDecimal previousPercent, boolean newHigh,
		boolean newLow) {

	public static Announcement of(Verdict verdict) {
		return new Announcement(verdict, null, false, false);
	}
}
