package capital.scalable.agent.schedule.repository;

import java.util.HashMap;
import java.util.Map;

import capital.scalable.agent.engine.service.ExtremeTrackerService;

/**
 * Extremes in memory, for a run with no database.
 *
 * <p>Loads hand out a copy, because the persistent implementation cannot return a live view and
 * the two must not differ.
 */
public final class InMemoryExtremeStateRepository implements ExtremeStateRepository {

	private volatile Map<String, ExtremeTrackerService.Extreme> extremes = Map.of();

	@Override
	public Map<String, ExtremeTrackerService.Extreme> load() {
		return new HashMap<>(this.extremes);
	}

	@Override
	public void save(Map<String, ExtremeTrackerService.Extreme> extremes) {
		this.extremes = Map.copyOf(extremes);
	}
}
