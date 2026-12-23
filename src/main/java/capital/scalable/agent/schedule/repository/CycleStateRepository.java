package capital.scalable.agent.schedule.repository;

import java.time.Instant;
import java.util.Optional;

/**
 * When the monitor last completed a cycle.
 *
 * <p>This is how a missed cycle is detected after the machine sleeps: the next run compares the
 * stored instant against now and treats an unexplained gap as missed. Detection is by persisted
 * timestamp rather than OS sleep/wake events, which keeps it platform-independent.
 *
 * <p>Never expires — a TTL here would erase the very fact used to notice the gap (design D10).
 */
public interface CycleStateRepository {

	/** When the last cycle completed, or empty if none ever has. */
	Optional<Instant> lastCompleted();

	/** Total cycles completed, for the counter the current system already keeps. */
	long count();

	void recordCompleted(Instant when);

	/** When the daily P/L notice last closed a day, or empty if it never has. */
	Optional<Instant> lastPnlNotice();

	void recordPnlNotice(Instant when);
}
