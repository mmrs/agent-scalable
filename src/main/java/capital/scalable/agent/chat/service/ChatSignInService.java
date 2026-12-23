package capital.scalable.agent.chat.service;

import java.util.concurrent.CountDownLatch;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BiConsumer;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.schedule.service.SessionExpiryService;

/**
 * The bot's {@code /login}: starts the read-only sign-in the user asked for, hands back its link,
 * and confirms READ-ONLY once the user has finished it (rule 2).
 *
 * <p>Reached only from the poller's command handling, before any model is involved, and only for
 * the authorised chat. The chat model has no grant that reaches it.
 */
@Slf4j
@RequiredArgsConstructor
public class ChatSignInService {

	/** How {@link #start()} opens its reply when nothing began. */
	public static final String NOT_STARTED = "Couldn't start the sign-in";

	private final ScClient client;

	/** Uncached on purpose: a cached answer could describe the session this sign-in replaced. */
	private final SessionModeDetectorService modes;

	private final AlertDeliveryService delivery;

	private final SessionExpiryService expiry;

	private final Clock clock;

	private final Duration timeout;

	/** Told how each sign-in ended and what the chat was sent, so others can record it at once. */
	private BiConsumer<ScClient.SignInEnd, String> afterSignIn = (end, message) -> { };

	public void afterSignIn(BiConsumer<ScClient.SignInEnd, String> action) {
		this.afterSignIn = action;
	}

	/**
	 * Starts the sign-in and returns the reply for the chat: the link and code, or why it could
	 * not start. The outcome follows as a separate message when the user has finished.
	 */
	public String start() {
		return start(() -> { });
	}

	/** @param begun run once a sign-in really began, and always before how it ended is told */
	public String start(Runnable begun) {
		CountDownLatch told = new CountDownLatch(1);
		ScClient.SignInStart started;
		try {
			started = this.client.startReadOnlySignIn(end -> {
				awaitQuietly(told);
				finished(end);
			});
			try {
				begun.run();
			}
			finally {
				told.countDown();
			}
		}
		catch (RuntimeException ex) {
			// A refusal or a missing CLI: said plainly, and nothing else happens.
			return NOT_STARTED + ": " + ex.getMessage();
		}
		if (Objects.isNull(started.link())) {
			String printed = started.lines().isEmpty() ? "nothing"
					: String.join("\n", started.lines());
			return "The sign-in started but printed no link. It said:\n" + printed;
		}
		String code = started.lines().stream()
				.filter(line -> line.toLowerCase(Locale.ROOT).contains("code") && !line.contains("https://"))
				.findFirst().orElse("");
		return "🔑 Read-only sign-in started. Open the link, sign in and approve in the app:\n"
				+ started.link() + "\n"
				+ (code.isEmpty() ? "" : code + "\n")
				+ "It waits up to " + this.timeout.toMinutes() + " minutes.";
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	/** Told once, from the sign-in's own thread, when it exits or is stopped. */
	void finished(ScClient.SignInEnd end) {
		String message = outcome(end);
		this.delivery.notifyOperationalHtml(message);
		try {
			this.afterSignIn.accept(end, message);
		}
		catch (RuntimeException ex) {
			log.warn("Recording how the sign-in ended failed: {}", ex.getClass().getSimpleName());
		}
	}

	/** The message for how the sign-in ended. Public so the pushed-message inventory can send it. */
	public String outcome(ScClient.SignInEnd end) {
		if (end.timedOut()) {
			return "⌛ Sign-in timed out; nothing changed. Reply /login to try again.";
		}
		if (!Objects.equals(end.exitCode(), 0)) {
			return "❌ Sign-in ended with exit code " + end.exitCode()
					+ "; nothing changed. Reply /login to try again.";
		}
		SessionMode mode;
		try {
			mode = this.modes.detect(this.client).session();
		}
		catch (BrokerException ex) {
			mode = SessionMode.UNKNOWN;
		}
		if (mode == SessionMode.READ_ONLY) {
			return "✅ Signed in, <b>READ-ONLY</b>. Next sign-in due around <b>"
					+ this.expiry.nextDue(this.clock.instant()) + "</b> (estimated).";
		}
		log.warn("Sign-in finished but the session reads {}", mode.label());
		return "⚠️ Sign-in finished, but the session reads <b>" + mode.label()
				+ "</b>, not READ-ONLY. Nothing else was done; check it yourself.";
	}
}
