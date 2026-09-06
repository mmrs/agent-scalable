package capital.scalable.agent.usage.model;

/**
 * A day's model spend.
 *
 * <p>Separate from the call counts because it answers a different question: how many times the
 * agent called out, versus what those calls consumed. Only {@code API} calls carry any of it.
 */
public record UsageSpend(long tokensIn, long tokensOut, long cacheReadTokens,
		long cacheWriteTokens,
		/** Reported by some CLIs only; zero means none was reported, not none was spent. */
		long thinkingTokens, double costUsd,
		/**
		 * Model calls that reported no price. Beside a zero cost this says "unknown", not "free":
		 * a CLI that never prices a run adds calls here and nothing to the dollars.
		 */
		long unpricedModelCalls) {

	public static final UsageSpend NONE = new UsageSpend(0, 0, 0, 0, 0, 0d, 0);

	public boolean isEmpty() {
		return this.tokensIn == 0 && this.tokensOut == 0 && this.cacheReadTokens == 0
				&& this.cacheWriteTokens == 0 && this.thinkingTokens == 0 && this.costUsd == 0d
				&& this.unpricedModelCalls == 0;
	}
}
