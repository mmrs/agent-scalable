package capital.scalable.agent.migration;

import java.util.List;

import capital.scalable.agent.config.SettingsStore;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * Removes the projection solver's bounds, tolerance and iteration cap: numerics rather than a
 * preference, now fixed in code as {@code ProjectionProperties.Solver.DEFAULT}.
 *
 * <p>The seed no longer ships them, so a stored copy would only be skipped with a warning at
 * every start. An older jar seeds them back with their defaults.
 */
@ChangeUnit(id = "retireSolverSettings-034", order = "034", author = "system")
public class M034RetireSolverSettings {

	static final List<String> RETIRED = List.of("agent.projection.solver.lower",
			"agent.projection.solver.upper", "agent.projection.solver.tolerance",
			"agent.projection.solver.max-iterations");

	private final MongoTemplate mongo;

	public M034RetireSolverSettings(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		this.mongo.remove(new Query(Criteria.where("_id").in(RETIRED)), SettingsStore.COLLECTION);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar re-seeds a missing key with its default.
	}
}
