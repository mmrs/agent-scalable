package capital.scalable.agent.store;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import capital.scalable.agent.engine.AlertState;

/**
 * Repositories that keep everything in memory.
 *
 * <p>Exists so the engine and parity suites run with no database — a test proving the agent will
 * not trade should not be the least reliable one in the build because a service was down. Also
 * the reference behaviour the MongoDB implementations must match.
 *
 * <p>Not for production: nothing here survives a restart, and losing alert state re-fires alerts
 * the user has already seen.
 */
public final class InMemoryRepositories {

	private InMemoryRepositories() {
	}

	public static AlertStateRepository alertState() {
		return new InMemoryAlertState();
	}

	public static CycleStateRepository cycleState() {
		return new InMemoryCycleState();
	}

	public static ChatOffsetRepository chatOffset() {
		return new InMemoryChatOffset();
	}

	public static ExtremeStateRepository extremeState() {
		return new InMemoryExtremeState();
	}

	static final class InMemoryExtremeState implements ExtremeStateRepository {

		private volatile java.util.Map<String, capital.scalable.agent.engine.ExtremeTracker.Extreme>
				extremes = java.util.Map.of();

		@Override
		public java.util.Map<String, capital.scalable.agent.engine.ExtremeTracker.Extreme> load() {
			// A copy, for the same reason AlertState hands one out: the persistent
			// implementations cannot return a live view, and the two must not differ.
			return new java.util.HashMap<>(this.extremes);
		}

		@Override
		public void save(java.util.Map<String,
				capital.scalable.agent.engine.ExtremeTracker.Extreme> extremes) {
			this.extremes = java.util.Map.copyOf(extremes);
		}
	}

	static final class InMemoryAlertState implements AlertStateRepository {

		private volatile AlertState state = AlertState.empty();

		@Override
		public AlertState load() {
			// A copy, so a caller mutating what it loaded cannot change stored state without
			// saving — the persistent implementations cannot behave any other way, and the two
			// must not differ.
			return this.state.isFresh() ? AlertState.empty() : AlertState.of(this.state.readings());
		}

		@Override
		public void save(AlertState state) {
			this.state = AlertState.of(state.readings());
		}
	}

	static final class InMemoryChatOffset implements ChatOffsetRepository {

		private final AtomicLong offset = new AtomicLong();

		@Override
		public Optional<Long> read() {
			// Never empty. Without a database there is nothing that could have gone unreadable,
			// and reporting otherwise would make a fresh process skip a queue it has every right
			// to answer.
			return Optional.of(this.offset.get());
		}

		@Override
		public void write(long offset) {
			this.offset.set(offset);
		}
	}

	static final class InMemoryCycleState implements CycleStateRepository {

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
}
