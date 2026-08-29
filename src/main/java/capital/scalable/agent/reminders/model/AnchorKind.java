package capital.scalable.agent.reminders.model;

/**
 * What a reminder is owed against.
 *
 * <p>Both are portfolio events. The same machinery would serve an arbitrary to-do list; that it
 * does not is a decision, and widening it belongs in a change of its own.
 */
public enum AnchorKind {

	/** A named instant. Resolves to one event, so it is delivered once and cannot recur. */
	AT,

	/**
	 * The next earnings report of a followed instrument, resolved from the stored calendar.
	 *
	 * <p>Names the instrument, never a date — which is what lets one reminder serve every future
	 * report of that name, and what makes a reporting date that moves a non-event.
	 */
	BEFORE_EARNINGS
}
