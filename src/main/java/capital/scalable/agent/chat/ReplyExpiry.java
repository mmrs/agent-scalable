package capital.scalable.agent.chat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Deletes the bot's own replies once their time is up.
 *
 * <p>For a shared or shoulder-surfed phone. Three limits, stated rather than implied, because each
 * one would otherwise be discovered as a surprise:
 *
 * <ul>
 * <li>the question stays. Telegram lets a bot delete only its own messages in a private chat.
 * <li>the timing is approximate. Sweeping happens once per poll tick, so a reply outlives its
 * window by up to the long-poll timeout.
 * <li>it is a real deletion on every synced device, but not a shred — and the full exchange
 * remains in the audit log while that is on.
 * </ul>
 */
public class ReplyExpiry {

	private record Pending(Instant due, String chatId, long messageId) {
	}

	private final TelegramClient telegram;

	private final Duration window;

	private final java.time.Clock clock;

	private final List<Pending> pending = new ArrayList<>();

	public ReplyExpiry(TelegramClient telegram, Duration window, java.time.Clock clock) {
		this.telegram = telegram;
		this.window = window;
		this.clock = clock;
	}

	public boolean isEnabled() {
		return !this.window.isZero() && !this.window.isNegative();
	}

	/** Queue a just-sent reply for deletion. */
	public synchronized void schedule(String chatId, List<Long> messageIds) {
		if (!isEnabled() || messageIds == null || messageIds.isEmpty()) {
			return;
		}
		Instant due = Instant.now(this.clock).plus(this.window);
		for (Long messageId : messageIds) {
			this.pending.add(new Pending(due, chatId, messageId));
		}
	}

	/**
	 * Delete whatever is due.
	 *
	 * @return how many were actually removed
	 */
	public int sweep() {
		List<Pending> due = takeDue();
		int removed = 0;
		for (Pending item : due) {
			try {
				this.telegram.deleteMessage(item.chatId(), item.messageId());
				removed++;
			}
			catch (RuntimeException ex) {
				// Dropped rather than requeued. The usual cause is that it is already gone, and
				// retrying forever would turn one deleted message into an endless call per tick.
			}
		}
		return removed;
	}

	public synchronized int pendingCount() {
		return this.pending.size();
	}

	private synchronized List<Pending> takeDue() {
		if (this.pending.isEmpty()) {
			return List.of();
		}
		Instant now = Instant.now(this.clock);
		List<Pending> due = new ArrayList<>();
		this.pending.removeIf(item -> {
			if (!item.due().isAfter(now)) {
				due.add(item);
				return true;
			}
			return false;
		});
		return due;
	}
}
