package capital.scalable.agent.schedule.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/** Cycle state in memory, for a run with no database. */
public final class InMemoryCycleStateRepository implements CycleStateRepository {

	private final AtomicLong completed = new AtomicLong();

	private volatile Instant last;

	@Override
	public Optional<Instant> lastCompleted() {
		return Optional.ofNullable(this.last);
	}

	@Override
	public long count() {
		return this.completed.get();
	}

	@Override
	public void recordCompleted(Instant when) {
		this.last = when;
		this.completed.incrementAndGet();
	}
}
