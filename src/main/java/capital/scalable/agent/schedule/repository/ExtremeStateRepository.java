package capital.scalable.agent.schedule.repository;

import java.util.Map;

import capital.scalable.agent.engine.service.ExtremeTracker;

/**
 * The running highs and lows, durable across restarts.
 *
 * <p>They lived in a field of {@code MonitorCycle} before, which made every restart a quiet
 * amnesia: "highest since tracking began" restarted at that day's price, and the 🔺/🔻 flags
 * decorated records that were not records. The Python system kept them in {@code
 * alert_state.json} for exactly this reason.
 */
public interface ExtremeStateRepository {

	/** Everything known, empty on a fresh install. */
	Map<String, ExtremeTracker.Extreme> load();

	/** Replaces the known set with this one; an ISIN absent here is forgotten. */
	void save(Map<String, ExtremeTracker.Extreme> extremes);
}
