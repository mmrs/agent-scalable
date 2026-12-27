package capital.scalable.agent.engine.model;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What the agent has already said, so it does not say it again unchanged.
 *
 * <p>Keyed by instrument *and* kind: a holding that alerted as a SELL and later crosses the buy
 * line is a different statement, and must not be silenced by the earlier one.
 *
 * <p>What a reading means follows from its key's kind — a P/L percentage for verdicts, an anchor
 * price for a watch anchor; see {@link AlertKey}. There is no timestamp anywhere in here —
 * re-alerting is decided by movement alone, never by elapsed time.
 */
public class AlertState {

	private final Map<AlertKey, BigDecimal> lastReading = new HashMap<>();

	/** Streaks of same-direction alerts. A key absent here has a reading but no run. */
	private final Map<AlertKey, Run> runs = new HashMap<>();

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

	public static AlertState of(Map<AlertKey, BigDecimal> readings) {
		AlertState state = new AlertState(false);
		state.lastReading.putAll(readings);
		return state;
	}

	public static AlertState of(Map<AlertKey, BigDecimal> readings, Map<AlertKey, Run> runs) {
		AlertState state = of(readings);
		state.runs.putAll(runs);
		return state;
	}

	/** The reading this instrument last alerted at, for this kind. */
	public Optional<BigDecimal> last(AlertKey key) {
		return Optional.ofNullable(this.lastReading.get(key));
	}

	public void record(AlertKey key, BigDecimal reading) {
		this.lastReading.put(key, reading);
	}

	/** The streak this instrument is on, for this kind — empty when there is none. */
	public Optional<Run> run(AlertKey key) {
		return Optional.ofNullable(this.runs.get(key));
	}

	/** Replace the run; null ends it. The reading is untouched either way. */
	public void recordRun(AlertKey key, Run run) {
		if (Objects.isNull(run)) {
			this.runs.remove(key);
		}
		else {
			this.runs.put(key, run);
		}
	}

	/** Forget one reading and its run: by pruning, or when the opposite verdict takes its place. */
	public void forget(AlertKey key) {
		this.lastReading.remove(key);
		this.runs.remove(key);
	}

	public boolean isFresh() {
		return this.fresh;
	}

	public void markSeeded() {
		this.fresh = false;
	}

	public Map<AlertKey, BigDecimal> readings() {
		return Map.copyOf(this.lastReading);
	}

	public Map<AlertKey, Run> runs() {
		return Map.copyOf(this.runs);
	}
}
