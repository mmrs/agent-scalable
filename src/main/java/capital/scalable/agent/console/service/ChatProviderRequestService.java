package capital.scalable.agent.console.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.chat.service.ChatProviderSwitchService;
import capital.scalable.agent.chat.service.ChatProviderSwitchService.Choice;
import capital.scalable.agent.chat.service.ChatProviderSwitchService.Outcome;
import capital.scalable.agent.console.service.TelegramCodeHold.RefusedException;

/** {@code /use} from the Settings page, held until the code sent to Telegram comes back. */
public class ChatProviderRequestService {

	/** The switch waiting for its code. */
	public record Pending(String provider, Instant until) {
	}

	private final ChatProviderSwitchService providers;

	private final TelegramCodeHold codes;

	private final ActivityService activity;

	/** What the code now out was sent for. */
	private String wanted;

	public ChatProviderRequestService(ChatProviderSwitchService providers, TelegramCodeHold codes,
			ActivityService activity) {
		this.providers = providers;
		this.codes = codes;
		this.activity = activity;
	}

	/** Every provider the chat can use; empty where the chat bridge is off. */
	public List<Choice> choices() {
		return this.providers.choices();
	}

	/** Sends a code; nothing is sent for a switch that would be refused. */
	public synchronized Instant propose(String user, String provider) {
		this.providers.refusal(provider).ifPresent(reason -> {
			throw new RefusedException(reason);
		});
		// After the code is out: a refused request leaves the earlier code, and what it was sent for.
		Instant until = this.codes.issue(user, (code, ttl) -> telegramText(provider, code, ttl));
		this.wanted = provider;
		return until;
	}

	public synchronized Optional<Pending> pending(String user) {
		return this.codes.pending(user).map(until -> new Pending(this.wanted, until));
	}

	public synchronized void cancel(String user) {
		this.codes.cancel(user);
	}

	/** Switches for the right code in time, and says what happened; empty for a wrong or late code. */
	public synchronized Optional<String> confirm(String user, String code) {
		if (!this.codes.claim(user, code)) {
			return Optional.empty();
		}
		Outcome outcome = this.providers.use(this.wanted);
		if (!outcome.switched()) {
			throw new RefusedException(outcome.reply());
		}
		this.activity.record(Kind.CHAT_PROVIDER, "Telegram chat now answers with " + this.wanted
				+ ", changed from the console", "you");
		return Optional.of(outcome.reply());
	}

	/** The confirmation as Telegram shows it, so a code is never confirmed blind. */
	public static String telegramText(String provider, String code, Duration ttl) {
		return "🤖 Console change: this chat answers with " + provider + "\nCode: " + code
				+ "\nWorks once, for " + ttl.toMinutes() + " minutes. If you did not ask for it, "
				+ "ignore it and nothing changes.";
	}
}
