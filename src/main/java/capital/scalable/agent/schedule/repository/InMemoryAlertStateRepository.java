package capital.scalable.agent.schedule.repository;

import capital.scalable.agent.engine.model.AlertState;

/**
 * Alert state in memory, for a run with no database.
 *
 * <p>The reference behaviour the MongoDB implementation must match: loads hand out a copy, so a
 * caller mutating what it loaded cannot change stored state without saving.
 */
public final class InMemoryAlertStateRepository implements AlertStateRepository {

	private volatile AlertState state = AlertState.empty();

	@Override
	public AlertState load() {
		return this.state.isFresh() ? AlertState.empty() : AlertState.of(this.state.readings());
	}

	@Override
	public void save(AlertState state) {
		this.state = AlertState.of(state.readings());
	}
}
