package capital.scalable.agent.config;

/**
 * The kinds of rule-driven alert a channel can subscribe to.
 *
 * <p>Routing vocabulary only: what fires is decided by the engine and the schedules; these names decide
 * where the result is allowed to land. On-request messages — samples, reports, health notices — are not
 * routed by kind, because something the user asked for is not something to filter.
 */
public enum AlertKind {

	SELL,

	BUY,

	/** Watchlist band moves — typically far more instruments than are held. */
	WATCH,

	/** The earnings digest, including its "nothing today" line. */
	EARNINGS,

	/**
	 * Something the user asked to be told, ahead of an event they chose.
	 *
	 * <p>Its own kind rather than {@link #EARNINGS}, though most reminders wait on a report: a
	 * channel may want the reminders it asked for without the daily digest, or the reverse, and one
	 * kind for both makes that impossible.
	 *
	 * <p>The only kind here that is not rule-driven. The text is the user's own and the agent's
	 * sole judgement is whether it is still in time to be worth sending.
	 */
	REMINDER
}
