package capital.scalable.agent.reminders.service;

import capital.scalable.agent.reminders.model.ReminderCard;

/**
 * Where a reminder goes once it is owed.
 *
 * <p>A port, so deciding whether a reminder speaks does not depend on the channel it speaks
 * through — and so the firing rules can be tested without a chat bridge in the picture.
 */
public interface ReminderDelivery {

	/**
	 * What became of one card.
	 *
	 * <p>Suppressed is not failed. A channel deliberately not carrying reminders is a decision,
	 * not an outage, and retrying it every minute buys nothing but log lines.
	 */
	enum Outcome {

		/** Reached the user. Stamp it. */
		DELIVERED,

		/** Deliberately not carried. Leave it owed, say so once, and do not warn. */
		SUPPRESSED,

		/** Tried and threw. Leave it owed and try again while the window is open. */
		FAILED
	}

	Outcome deliver(ReminderCard card);
}
