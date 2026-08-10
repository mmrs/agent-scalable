package capital.scalable.agent.engine;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * What the agent has already said, so it does not say it again unchanged.
 *
 * <p>Keyed by instrument *and* action: a holding that alerted as a SELL and later crosses the buy
 * line is a different statement, and must not be silenced by the earlier one.
 *
 * <p>Readings are percentages, not prices, because the gates are expressed in percentage points.
 * There is no timestamp anywhere in here — re-alerting is decided by movement alone, never by
 * elapsed time.
 */
public class AlertState {

	private final Map<String, BigDecimal> lastReading = new HashMap<>();

	private boolean fresh;

	/**
	 * @param fresh true when no prior state exists, so the first cycle records without emitting
	 */
	public AlertState(boolean fresh) {
		this.fresh = fresh;
	}

	public static AlertState empty() {
		return new AlertState(true);
	}

	public static AlertState of(Map<String, BigDecimal> readings) {
		AlertState state = new AlertState(false);
		state.lastReading.putAll(readings);
		return state;
	}

	/** The reading this instrument last alerted at, for this action. */
	public Optional<BigDecimal> last(String key) {
		return Optional.ofNullable(this.lastReading.get(key));
	}

	public void record(String key, BigDecimal reading) {
		this.lastReading.put(key, reading);
	}

	/** Forget one reading. Used only by pruning, never as part of a cycle's normal work. */
	public void forget(String key) {
		this.lastReading.remove(key);
	}

	public boolean isFresh() {
		return this.fresh;
	}

	public void markSeeded() {
		this.fresh = false;
	}

	public Map<String, BigDecimal> readings() {
		return Map.copyOf(this.lastReading);
	}

	/** Distinct per action, so a SELL memory never silences a later BUY. */
	public static String key(Verdict verdict) {
		return verdict.isin() + "|" + verdict.action().name();
	}
}
