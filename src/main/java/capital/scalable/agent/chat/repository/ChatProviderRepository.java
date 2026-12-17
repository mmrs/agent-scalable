package capital.scalable.agent.chat.repository;

import java.util.Optional;

/**
 * Which provider a chat has chosen to answer it.
 *
 * <p>Durable, because a switch is a deliberate act: reverting it at the next deploy would make
 * the provider that answers depend on when the last restart happened.
 *
 * <p>Stored beside the conversation pointer but on its own fields: the pointer is forgotten
 * whenever the CLI refuses it, and clearing it leaves the choice standing.
 */
public interface ChatProviderRepository {

	/** Empty when the chat never chose, which means the configured default answers. */
	Optional<String> read(String chatId);

	void write(String chatId, String provider);
}
