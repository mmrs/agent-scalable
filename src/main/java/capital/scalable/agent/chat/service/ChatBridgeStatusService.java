package capital.scalable.agent.chat.service;

/**
 * Whether the chat bridge can answer anyone, and why not when it cannot.
 *
 * <p>Narrow on purpose. A status reading needs these two answers and nothing else from the poller,
 * which takes ten collaborators to build — depending on the whole thing made the reading impossible
 * to test without standing up a Telegram client, an audit log and a backend.
 */
public interface ChatBridgeStatusService {

	boolean isUsable();

	/** Empty when it can answer. */
	String unusableReason();
}
