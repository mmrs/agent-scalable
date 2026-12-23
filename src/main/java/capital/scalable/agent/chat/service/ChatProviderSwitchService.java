package capital.scalable.agent.chat.service;

import java.util.List;
import java.util.Optional;

/**
 * Which provider answers the authorised chat, and changing it: {@code /use} for the console.
 *
 * <p>Narrow on purpose. The console gets this and never the poller, which could be handed a
 * question or a {@code /login}.
 */
public interface ChatProviderSwitchService {

	/** One configured provider, and whether it is the one answering. */
	record Choice(String name, String model, boolean answering) {
	}

	/** What a switch came to, said as {@code /use} replies it. */
	record Outcome(boolean switched, String reply) {
	}

	/** Every configured provider, by name; empty when the bridge answers nobody. */
	List<Choice> choices();

	/** Why a switch to it would be refused, or empty when it would not. */
	Optional<String> refusal(String provider);

	/** Switches, and starts the conversation fresh; a refused switch leaves the choice standing. */
	Outcome use(String provider);
}
