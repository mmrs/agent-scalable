package capital.scalable.agent.schedule.repository;

import org.junit.jupiter.api.DisplayName;

/** The in-memory implementations, held to the shared contract. */
@DisplayName("in-memory repositories")
class InMemoryRepositoriesContractTest extends RepositoryContract {

	private final AlertStateRepository alertState = new InMemoryAlertStateRepository();

	private final CycleStateRepository cycleState = new InMemoryCycleStateRepository();

	@Override
	protected AlertStateRepository alertState() {
		return this.alertState;
	}

	@Override
	protected CycleStateRepository cycleState() {
		return this.cycleState;
	}

	private final ExtremeStateRepository extremeState = new InMemoryExtremeStateRepository();

	@Override
	protected ExtremeStateRepository extremeState() {
		return this.extremeState;
	}
}
