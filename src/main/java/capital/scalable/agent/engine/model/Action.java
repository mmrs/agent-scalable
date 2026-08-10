package capital.scalable.agent.engine.model;

/**
 * What to do about a holding.
 *
 * <p>A muted holding still receives one of these — suppression governs whether an alert is sent,
 * never whether a verdict exists. A rule that was silenced must stay distinguishable from a rule
 * that never fired.
 */
public enum Action {

	/** Profit has reached the configured take-profit threshold. */
	SELL,

	/** The loss has reached the configured dip threshold — a candidate for averaging down. */
	BUY,

	/** Neither line has been crossed. */
	HOLD
}
