package capital.scalable.agent.schedule.repository;

import java.util.Map;

import capital.scalable.agent.engine.service.ExtremeTrackerService;

/**
 * The running highs and lows, durable across restarts.
 *
 * <p>They lived in a field of {@code MonitorCycleService} before, which made every restart a quiet
 * amnesia: "highest since tracking began" restarted at that day's price, and the 🔺/🔻 flags
 * decorated records that were not records. The Python system stored them for exactly this reason.
 */
public interface ExtremeStateRepository {

	/** Everything known, empty on a fresh install. */
	Map<String, ExtremeTrackerService.Extreme> load();

	/**
	 * Replaces the known set with this one; an ISIN absent from {@code next} is forgotten.
	 *
	 * <p>Takes what was loaded as well, so an unchanged extreme costs no write. Most cycles move
	 * nothing: a record is by definition rare, and rewriting every instrument every minute was
	 * what pushed a shared Atlas cluster past its replication timeout.
	 */
	void save(Map<String, ExtremeTrackerService.Extreme> previous,
			Map<String, ExtremeTrackerService.Extreme> next);
}
