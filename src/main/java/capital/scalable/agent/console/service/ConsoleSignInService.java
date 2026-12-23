package capital.scalable.agent.console.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.chat.service.ChatSignInService;
import capital.scalable.agent.console.service.TelegramCodeHold.RefusedException;

/**
 * The read-only broker sign-in started from the console's Session page: the same one /login
 * starts, behind a code sent to Telegram. The outcome, READ-ONLY checked, goes to Telegram as
 * it does for /login. The one console class that reaches the sign-in.
 */
public class ConsoleSignInService {

	/** What the sign-in printed for the page, and the link in it. */
	public record Started(String message, String link) {
	}

	private static final Pattern LINK = Pattern.compile("https://\\S+");

	/** Null where the sign-in is not wired, as on a fixture run. */
	private final ChatSignInService signIn;

	private final TelegramCodeHold codes;

	private final ActivityService activity;

	public ConsoleSignInService(ChatSignInService signIn, TelegramCodeHold codes, ActivityService activity) {
		this.signIn = signIn;
		this.codes = codes;
		this.activity = activity;
	}

	public boolean available() {
		return Objects.nonNull(this.signIn);
	}

	/** Sends a code; nothing is sent where there is no sign-in to start. */
	public Instant propose(String user) {
		if (!available()) {
			throw new RefusedException("The broker sign-in is not set up on this server. Nothing was "
					+ "started.");
		}
		return this.codes.issue(user, ConsoleSignInService::telegramText);
	}

	public Optional<Instant> pending(String user) {
		return this.codes.pending(user);
	}

	public void cancel(String user) {
		this.codes.cancel(user);
	}

	/**
	 * Starts the sign-in for the right code in time; empty for a wrong or late code.
	 *
	 * @throws RefusedException saying why nothing began, such as one already waiting for the user
	 */
	public Optional<Started> confirm(String user, String code) {
		if (!this.codes.claim(user, code)) {
			return Optional.empty();
		}
		String reply = this.signIn.start(() -> this.activity.record(Kind.BROKER_SIGN_IN,
				"Started a read-only broker sign-in from the console", "you"));
		if (reply.startsWith(ChatSignInService.NOT_STARTED)) {
			throw new RefusedException(reply);   // nothing began, so the page has nothing to wait for
		}
		Matcher link = LINK.matcher(reply);
		return Optional.of(new Started(reply, link.find() ? link.group() : null));
	}

	/** The confirmation as Telegram shows it, so a code is never confirmed blind. */
	public static String telegramText(String code, Duration ttl) {
		return "🔑 Console read-only broker sign-in\nCode: " + code + "\nWorks once, for "
				+ ttl.toMinutes() + " minutes. If you did not ask for it, ignore it and nothing starts.";
	}
}
