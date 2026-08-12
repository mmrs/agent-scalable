package capital.scalable.agent.schedule.service;

import java.util.List;
import java.util.function.Consumer;

import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.schedule.exception.StoreUnavailableException;
import capital.scalable.agent.schedule.repository.AlertStateRepository;

import org.springframework.stereotype.Service;

/**
 * Records what was said before it is said.
 *
 * <p>Read state, decide, <b>persist</b>, only then deliver. A chat send cannot be rolled back, so the
 * recoverable half goes first: a failed write means nothing was sent and nothing duplicates, whereas
 * deliver-then-save turns one failed write into the same alerts every cycle.
 *
 * <p>An unreadable store stops the cycle rather than reading as "nothing was ever alerted".
 */
@Service
public class AlertJournalService {

	private final AlertStateRepository repository;

	public AlertJournalService(AlertStateRepository repository) {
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
