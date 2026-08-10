package capital.scalable.agent.schedule.repository;

import java.util.List;
import java.util.function.Consumer;

import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.schedule.exception.StoreUnavailableException;

/**
 * Records what was said before it is said.
 *
 * <p>The ordering is the whole design. Alerting and remembering must both happen or neither, and
 * since neither the broker nor a chat service can be rolled back, the recoverable half goes first:
 *
 * <ol>
 * <li>read the previous state — a failure here stops the cycle, because the alternative is
 * treating an unreadable store as "nothing was ever alerted" and re-sending everything;
 * <li>decide what to say;
 * <li><b>persist</b> the new state;
 * <li>only then deliver.
 * </ol>
 *
 * <p>If persistence fails, delivery never happens and the cycle fails loudly. Nothing was sent, so
 * nothing is duplicated on the next run. Doing it the other way round — deliver, then save — turns
 * one failed write into the same alerts arriving every cycle until the store recovers, which is
 * how an agent gets muted.
 */
public class AlertJournal {

	private final AlertStateRepository repository;

	public AlertJournal(AlertStateRepository repository) {
		this.repository = repository;
	}

	/**
	 * @throws StoreUnavailableException if the previous state cannot be read
	 */
	public AlertState begin() {
		try {
			return this.repository.load();
		}
		catch (RuntimeException ex) {
			throw new StoreUnavailableException("Could not read alert state. Refusing to run a "
					+ "cycle: an unreadable store would look like nothing was ever alerted, and "
					+ "every open position would be reported again.", ex);
		}
	}

	/**
	 * Persist first, deliver second.
	 *
	 * @param deliver invoked only after the new state is safely stored
	 * @throws StoreUnavailableException if the state cannot be saved — {@code deliver} is not run
	 */
	public <T> void commit(AlertState state, List<Verdict> emitted, List<T> announcements,
			Consumer<List<T>> deliver) {
		try {
			this.repository.save(state);
		}
		catch (RuntimeException ex) {
			throw new StoreUnavailableException("Could not record " + emitted.size()
					+ " alert(s) before sending. Nothing was sent — sending first would repeat "
					+ "these every cycle until the store recovers.", ex);
		}
		deliver.accept(announcements);
	}
}
