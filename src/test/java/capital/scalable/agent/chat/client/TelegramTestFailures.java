package capital.scalable.agent.chat.client;

import java.util.List;

/**
 * Builds the client's package-private failures for tests in other packages.
 *
 * <p>{@code PartialSendException}'s constructor is deliberately package-private — in production
 * only {@code TelegramClient} may construct one. A test stubbing the client still has to raise
 * it, and this factory grants that without widening the production constructor.
 */
public final class TelegramTestFailures {

	private TelegramTestFailures() {
	}

	public static TelegramClient.PartialSendException partialSend(String message, int errorCode,
			List<Long> sentIds, String unsent) {
		return new TelegramClient.PartialSendException(message, errorCode, sentIds, unsent, null);
	}
}
