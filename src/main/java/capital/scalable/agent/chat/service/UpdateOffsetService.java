package capital.scalable.agent.chat.service;

import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Which Telegram updates have already been handled.
 *
 * <p>Telegram redelivers every update until a higher offset acknowledges it, so this is the only thing
 * preventing a message being answered twice. Two rules follow, opposed on purpose:
 *
 * <ul>
 * <li>The offset only ever moves <b>forward</b>. An out-of-order or stale value must not rewind
 * it, or every question since that point is answered again.
 * <li>When the stored offset is <b>unusable</b>, the backlog is skipped rather than replayed.
 * Losing an unanswered question is a nuisance; answering a week of old questions at once is a
 * malfunction the user cannot stop.
 * </ul>
 */
public class UpdateOffsetService {

	private long next;

	private UpdateOffsetService(long next) {
		this.next = next;
	}

	/** No prior state — start from whatever arrives next. */
	public static UpdateOffsetService fresh() {
		return new UpdateOffsetService(0);
	}

	public static UpdateOffsetService at(long next) {
		return new UpdateOffsetService(Math.max(0, next));
	}

	/**
	 * Recover from an unreadable stored offset by skipping whatever is already queued.
	 *
	 * @param pending update ids currently waiting; all are treated as already seen
	 */
	public static UpdateOffsetService skippingBacklog(List<Long> pending) {
		OptionalLong highest = pending.stream().mapToLong(Long::longValue).max();
		return new UpdateOffsetService(highest.isPresent() ? highest.getAsLong() + 1 : 0);
	}

	/** The value to send to Telegram: one past the last update handled. */
	public long value() {
		return this.next;
	}

	/**
	 * Record an update as handled.
	 *
	 * @return the new offset if it advanced, or empty when the update was already covered
	 */
	public Optional<Long> acknowledge(long updateId) {
		long candidate = updateId + 1;
		if (candidate <= this.next) {
			// Already handled. Accepting this would rewind the offset and replay everything
			// between here and the true position.
			return Optional.empty();
		}
		this.next = candidate;
		return Optional.of(this.next);
	}

	/** Whether an update should be processed at all, given what has been acknowledged. */
	public boolean isNew(long updateId) {
		return updateId >= this.next;
	}
}
