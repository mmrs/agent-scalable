package capital.scalable.agent.chat.repository;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The poller's cursor, in memory — for fixture runs and database-less operation.
 *
 * <p>Not for production: a restart forgets the offset, and the read below explains why that is
 * survivable rather than harmful.
 */
public final class InMemoryChatOffsetRepository implements ChatOffsetRepository {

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
