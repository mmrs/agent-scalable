package capital.scalable.agent.chat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import capital.scalable.agent.broker.SessionMode;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.store.ChatOffsetRepository;

/**
 * Asks Telegram for questions and answers them.
 *
 * <p>The inbound half of the bridge, and deliberately the paranoid half. It answers exactly one
 * configured chat, because a bot token is a bearer secret and the sender allow-list is what stands
 * between a leaked one and someone reading a real brokerage account. It computes nothing about the
 * portfolio itself — every figure in a reply comes from the backend, which gets them from the
 * agent's own tools.
 *
 * <p>Failure is contained at every level that could otherwise stop the loop: one bad update does
 * not stall the queue, one crashed answer does not end the poll, and a rejected format costs the
 * markup rather than the answer. A resident poller that exits is indistinguishable from one that is
 * switched off, so it does not exit.
 */
public class ChatPoller {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ChatPoller.class);

	private final ChatProperties properties;

	private final TelegramClient telegram;

	private final ChatAuthorisation authorisation;

	private final AnswerBackend backend;

	private final ChatOffsetRepository offsets;

	private final ChatAudit audit;

	private final ReplyExpiry expiry;

	private final Supplier<SessionMode> sessionMode;

	private final boolean fixtures;

	private final Clock clock;

	private SessionMode cachedMode;

	private Instant cachedAt;

	/** Whether the token conflict has already been reported; see {@link #reportPollFailure}. */
	private boolean conflicted;

	public ChatPoller(ChatProperties properties, TelegramClient telegram,
			ChatAuthorisation authorisation, AnswerBackend backend, ChatOffsetRepository offsets,
			ChatAudit audit, ReplyExpiry expiry, Supplier<SessionMode> sessionMode,
			boolean fixtures, Clock clock) {
		this.properties = properties;
		this.telegram = telegram;
		this.authorisation = authorisation;
		this.backend = backend;
		this.offsets = offsets;
		this.audit = audit;
		this.expiry = expiry;
		this.sessionMode = sessionMode;
		this.fixtures = fixtures;
		this.clock = clock;
	}

	/** Whether it has everything it needs to answer anyone at all. */
	public boolean isUsable() {
		return this.properties.isEnabled() && this.telegram.isConfigured()
				&& this.authorisation.isConfigured();
	}

	// ── the header ───────────────────────────────────────────────────────────

	/**
	 * The session mode stamped on every reply — checked, not assumed, and cached briefly.
	 *
	 * <p>A failed check reports {@code UNKNOWN}. Reporting the reassuring answer instead would put
	 * a verified-looking READ-ONLY badge on a reply where nothing was verified.
	 */
	SessionMode currentMode() {
		Instant now = Instant.now(this.clock);
		if (this.cachedMode != null && this.cachedAt != null
				&& Duration.between(this.cachedAt, now).compareTo(this.properties.headerCache()) < 0) {
			return this.cachedMode;
		}
		SessionMode mode;
		try {
			mode = this.sessionMode.get();
		}
		catch (RuntimeException ex) {
			log.warn("Session-mode check failed ({}); the reply will say UNKNOWN.", ex.getMessage());
			mode = SessionMode.UNKNOWN;
		}
		this.cachedMode = mode == null ? SessionMode.UNKNOWN : mode;
		this.cachedAt = now;
		return this.cachedMode;
	}

	/** Header plus formatted answer, ready to send. */
	String compose(String answer) {
		String body = TelegramMarkup.toHtml(TelegramMarkup.stripModeLine(answer));
		if (!this.properties.isHeaderShown()) {
			return body;
		}
		return (ChatHeader.render(currentMode(), this.properties.model(), this.fixtures)
				+ "\n" + body).strip();
	}

	// ── one message ──────────────────────────────────────────────────────────

	/**
	 * Handle a single update.
	 *
	 * @return true when a reply was delivered
	 */
	public boolean handle(TelegramClient.Update update) {
		String chat = update.chatId() == null ? "" : update.chatId();
		String text = update.text() == null ? "" : update.text().strip();

		ChatAuthorisation.Decision decision = this.authorisation.decide(chat);
		if (!decision.authorised()) {
			// Recorded, not silently dropped: an unauthorised message is the first sign a token
			// has escaped, and discarding it quietly destroys that evidence.
			log.warn("Ignored a message from an unauthorised chat ({}).", decision.reason());
			this.audit.record(new ChatAudit.Entry(false, chat, text, null, null, false, null, 0,
					AnswerBackend.Usage.NONE));
			return false;
		}
		if (text.isEmpty()) {
			return false;
		}

		log.info("Question: {}", text.length() > 120 ? text.substring(0, 120) : text);
		long started = System.nanoTime();
		String error = null;
		String answer;
		AnswerBackend.Usage usage = AnswerBackend.Usage.NONE;
		try {
			AnswerBackend.Answer produced = this.backend.answer(text);
			answer = produced.text();
			usage = produced.usage();
		}
		catch (BackendException ex) {
			error = ex.getMessage();
			answer = "⚠️ Couldn't answer that — " + ex.getMessage();
		}
		catch (RuntimeException ex) {
			// One bad answer must not end the loop, and the user must still hear something.
			error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
			log.warn("The backend failed: {}", error);
			answer = "⚠️ Something went wrong answering that. Check the server log.";
		}

		String message = compose(answer);
		Delivery delivery = deliver(chat, message);
		if (delivery.error() != null && error == null) {
			error = delivery.error();
		}

		this.audit.record(new ChatAudit.Entry(true, chat, text,
				TelegramMarkup.htmlToPlain(message), currentMode().label(), delivery.delivered(),
				error, Duration.ofNanos(System.nanoTime() - started).toMillis(), usage));
		return delivery.delivered();
	}

	private record Delivery(boolean delivered, String error) {
	}

	/**
	 * Send as HTML; if Telegram refuses the markup, retry flattened.
	 *
	 * <p>A formatting bug must never cost the user the answer. The retry covers only the part that
	 * did not arrive, so a failure half-way through a long reply does not deliver the first half
	 * twice.
	 */
	private Delivery deliver(String chat, String message) {
		String parseMode = this.properties.isHtml() ? "HTML" : "";
		String outgoing = parseMode.isEmpty() ? TelegramMarkup.htmlToPlain(message) : message;
		String retry;
		try {
			this.expiry.schedule(chat, this.telegram.send(chat, outgoing, parseMode));
			return new Delivery(true, null);
		}
		catch (TelegramClient.PartialSendException ex) {
			this.expiry.schedule(chat, ex.sentIds());
			if (parseMode.isEmpty()) {
				log.warn("Reply failed: {}", ex.getMessage());
				return new Delivery(false, "reply failed: " + ex.getMessage());
			}
			retry = ex.unsent();
			log.warn("HTML reply refused ({}); retrying {} as plain text.", ex.getMessage(),
					ex.sentIds().isEmpty() ? "it" : "the rest");
		}
		catch (TelegramClient.TelegramException ex) {
			// The common shape of a refused reply: the first part is rejected, so nothing was
			// sent and there is no PartialSend to carry the remainder. Falling through to the
			// generic handler here meant "can't parse entities" cost the whole answer — which is
			// precisely the outcome the plain-text retry exists to prevent.
			if (parseMode.isEmpty()) {
				log.warn("Reply failed: {}", ex.getMessage());
				return new Delivery(false, "reply failed: " + ex.getMessage());
			}
			retry = message;
			log.warn("HTML reply refused ({}); retrying as plain text.", ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Reply failed: {}", ex.getMessage());
			return new Delivery(false, "reply failed: " + ex.getMessage());
		}

		try {
			this.expiry.schedule(chat,
					this.telegram.send(chat, TelegramMarkup.htmlToPlain(retry), ""));
			return new Delivery(true, null);
		}
		catch (TelegramClient.PartialSendException ex) {
			this.expiry.schedule(chat, ex.sentIds());
			log.warn("Plain-text retry failed: {}", ex.getMessage());
			return new Delivery(false, "reply failed: " + ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Plain-text retry failed: {}", ex.getMessage());
			return new Delivery(false, "reply failed: " + ex.getMessage());
		}
	}

	// ── the loop ─────────────────────────────────────────────────────────────

	/**
	 * Fetch and handle one batch.
	 *
	 * @return the next offset to request
	 */
	public long pollOnce(long offset) {
		this.expiry.sweep();
		List<TelegramClient.Update> updates = this.telegram.getUpdates(offset);
		long highest = offset;
		for (TelegramClient.Update update : updates) {
			// The id is read inside the guard, not above it. Reading it outside meant a shapeless
			// update threw out of the whole batch, the offset was never returned, and the same
			// batch came back forever — one bad update stalling the queue, which is precisely
			// what this guard exists to prevent.
			try {
				highest = Math.max(highest, update.updateId() + 1);
				handle(update);
			}
			catch (RuntimeException ex) {
				log.warn("Update {} failed: {}: {}", update.updateId(),
						ex.getClass().getSimpleName(), ex.getMessage());
			}
		}
		this.expiry.sweep();
		return highest;
	}

	/** One iteration: poll, handle, and persist the offset if it moved. */
	public void runCycle() {
		long offset = currentOffset();
		long next = pollOnce(offset);
		if (this.conflicted) {
			log.info("The other poller has stopped; this one is answering again.");
			this.conflicted = false;
		}
		// Memory first: everything below `next` is answered, and persisting before advancing
		// meant a store blip after an answer re-fetched and re-answered the same question —
		// a fresh model call and a duplicate reply on every backoff until the store recovered.
		// The stored offset only matters to the next process; this one trusts its own memory.
		this.position = next;
		if (this.persisted == null || this.persisted != next) {
			this.offsets.write(next);
			this.persisted = next;
		}
	}

	private Long position;

	/** What the store last confirmed, so a failed write is retried on the next cycle. */
	private Long persisted;

	private long currentOffset() {
		if (this.position != null) {
			return this.position;
		}
		Optional<Long> stored = this.offsets.read();
		this.position = stored.orElseGet(this::skipBacklog);
		this.persisted = this.position;
		return this.position;
	}

	/**
	 * Skip whatever Telegram is still holding, answering none of it.
	 *
	 * <p>Reached when the stored offset cannot be read. Starting from zero instead would replay up
	 * to a day of questions, each one a real model call — a malfunction the user watches happen and
	 * cannot stop.
	 */
	private long skipBacklog() {
		try {
			List<Long> pending = new ArrayList<>();
			for (TelegramClient.Update update : this.telegram.getUpdates(-1)) {
				pending.add(update.updateId());
			}
			long resumed = UpdateOffset.skippingBacklog(pending).value();
			log.warn("The stored offset was unreadable — skipping the backlog, resuming at {}.",
					resumed);
			this.offsets.write(resumed);
			return resumed;
		}
		catch (RuntimeException ex) {
			log.warn("The stored offset was unreadable and the resync failed ({}); starting from 0.",
					ex.getMessage());
			return 0L;
		}
	}

	/**
	 * Turn a failed cycle into at most one log line per condition.
	 *
	 * <p>A 409 is not transient: Telegram allows one poller per token, so it means another instance
	 * holds it — commonly this agent still running on the other machine. Retrying cannot clear it,
	 * and repeating that every backoff turns an actionable fact into megabytes of identical lines.
	 * The transition is announced, then it stays quiet until the condition changes.
	 */
	public void reportPollFailure(Throwable failure) {
		if (failure == null) {
			return;
		}
		boolean conflict = failure instanceof TelegramClient.TelegramException telegramFailure
				&& telegramFailure.isPollerConflict();
		if (conflict && !this.conflicted) {
			log.warn("Another instance is polling this bot token — Telegram allows one at a time. "
					+ "Usually this agent running on a second machine. Stop the other one; "
					+ "retrying will not clear it.");
		}
		else if (!conflict) {
			log.warn("Chat poll failed ({}); retrying.", failure.getMessage());
		}
		this.conflicted = conflict;
	}
}
