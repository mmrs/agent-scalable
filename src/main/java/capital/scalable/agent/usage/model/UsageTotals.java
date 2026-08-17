package capital.scalable.agent.usage.model;

import java.time.LocalDate;

/**
 * Every day held, summed.
 *
 * <p>Bounded by the retention window on {@code usage_events}, not by when the agent started —
 * which is why the span is reported rather than assumed. Null days mean nothing is recorded at
 * all, and are distinct from a span of one day.
 */
public record UsageTotals(LocalDate firstDay, LocalDate lastDay, long cliCalls, long apiCalls,
		long httpCalls, UsageSpend spend) {

	public static final UsageTotals NONE = new UsageTotals(null, null, 0, 0, 0, UsageSpend.NONE);

	public long total() {
		return this.cliCalls + this.apiCalls + this.httpCalls;
	}

	public boolean isEmpty() {
		return total() == 0 && this.spend.isEmpty();
	}
}
