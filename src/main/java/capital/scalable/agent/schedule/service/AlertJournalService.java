package capital.scalable.agent.schedule.service;

import com.mongodb.MongoWriteConcernException;
import java.util.List;
import java.util.function.Consumer;

import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.schedule.exception.StoreUnavailableException;
import capital.scalable.agent.schedule.repository.AlertStateRepository;

import lombok.extern.slf4j.Slf4j;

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
@Slf4j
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
	 * <p>The rule has force only when there is something to deliver. A quiet cycle still writes its
	 * readings, and a failure there must not stop it: "could not record 0 alert(s) before sending"
	 * describes nothing that was going to be sent, so nothing could be sent twice.
	 *
	 * <p>A shared cluster timing out produces exactly that: cycles stopped and a MONITOR DOWN
	 * notice, for a housekeeping write.
	 *
	 * @param deliver invoked only after the new state is safely stored
	 * @return whether the state is stored; anything else due from it waits when it is not
	 * @throws StoreUnavailableException if the state cannot be saved and there was something to
	 *     deliver — {@code deliver} is then not run
	 */
	public <T> boolean commit(AlertState state, List<Verdict> emitted, List<T> announcements,
			Consumer<List<T>> deliver) {
		try {
			this.repository.save(state);
		}
		catch (RuntimeException ex) {
			if (ex.getCause() instanceof MongoWriteConcernException) {
				// Written, only not confirmed: the next cycle reads these as told, so tell them now.
				log.warn("Alert state was written but not confirmed by the replica set; "
						+ "the cycle continues.", ex);
				deliver.accept(announcements);
				return true;
			}
			if (!announcements.isEmpty()) {
				throw new StoreUnavailableException("Could not record " + emitted.size()
						+ " alert(s) before sending. Nothing was sent — sending first would repeat "
						+ "these every cycle until the store recovers.", ex);
			}
			// Nothing to send, so nothing can be sent twice. The readings are rewritten by the
			// next cycle; stopping this one would cost the whole cycle for a write with no
			// message behind it.
			log.warn("Alert state was not recorded this cycle; nothing was due to be sent, and "
					+ "the next cycle rewrites it.", ex);
			return false;
		}
		deliver.accept(announcements);
		return true;
	}
}
