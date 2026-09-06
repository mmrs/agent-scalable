package capital.scalable.agent.chat.repository;

import java.util.Optional;

/**
 * Which provider a chat has chosen to answer it.
 *
 * <p>Durable, because a switch is a deliberate act: reverting it at the next deploy would make
 * the provider that answers depend on when the last restart happened.
 *
 * <p>Kept apart from the conversation pointer, which is forgotten whenever the CLI refuses it —
 * a choice stored beside it would vanish with it.
 */
public interface ChatProviderRepository {

	/** Empty when the chat never chose, which means the configured default answers. */
	Optional<String> read(String chatId);

	void write(String chatId, String provider);
}
