package capital.scalable.agent.schedule.repository;

import capital.scalable.agent.engine.model.AlertState;

/**
 * Where the agent's memory of what it has already said lives.
 *
 * <p>The engine is written against this interface and never learns what backs it, so the verdict
 * rules stay a pure function of their inputs and every engine test runs with no database present.
 *
 * <p>This state must never expire. The re-alert gates measure movement from the last alert fired,
 * so losing it does not merely forget history — it re-fires alerts the user has already seen
 * (design D10).
 */
public interface AlertStateRepository {

	/** The stored state, or a fresh one when nothing has been recorded yet. */
	AlertState load();

	void save(AlertState state);
}
