package capital.scalable.agent.config;

/**
 * The kinds of rule-driven alert a channel can subscribe to.
 *
 * <p>Routing vocabulary only: what fires is decided by the engine and the schedules; these names
 * decide where the result is allowed to land. On-request messages — samples, reports, health
 * notices — are not routed by kind, because something the user asked for is not something to
 * filter.
 */
public enum AlertKind {

	SELL,

	BUY,

	/** Watchlist band moves — typically far more instruments than are held. */
	WATCH,

	/** The earnings digest, including its "nothing today" line. */
	EARNINGS
}
