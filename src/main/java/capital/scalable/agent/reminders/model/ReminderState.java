package capital.scalable.agent.reminders.model;

/**
 * Whether a reminder can still speak.
 *
 * <p>Not the outcome of any one event: a missed report does not end a reminder that has deliveries
 * left, because the next report is a different event. What a reminder last did for a given date is
 * recorded on the row beside these, not here.
 */
public enum ReminderState {

	/** Deliveries remain and the anchor may still resolve. */
	PENDING,

	/** The delivery limit is exhausted. Nothing further will be sent. */
	SPENT,

	/** Withdrawn by the user. The only thing that stops an unbounded reminder. */
	CANCELLED
}
