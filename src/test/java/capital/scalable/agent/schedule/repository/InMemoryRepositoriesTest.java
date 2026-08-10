package capital.scalable.agent.schedule.repository;

import org.junit.jupiter.api.DisplayName;

/** The in-memory implementations, held to the shared contract. */
@DisplayName("in-memory repositories")
class InMemoryRepositoriesTest extends RepositoryContract {

	private final AlertStateRepository alertState = InMemoryRepositories.alertState();

	private final CycleStateRepository cycleState = InMemoryRepositories.cycleState();

	@Override
	protected AlertStateRepository alertState() {
		return this.alertState;
	}

	@Override
	protected CycleStateRepository cycleState() {
		return this.cycleState;
	}

	private final ExtremeStateRepository extremeState = InMemoryRepositories.extremeState();

	@Override
	protected ExtremeStateRepository extremeState() {
		return this.extremeState;
	}
}
