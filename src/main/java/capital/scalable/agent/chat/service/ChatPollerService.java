package capital.scalable.agent.chat.service;

import java.util.Locale;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.client.TelegramMarkup;
import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.chat.repository.ChatConversationRepository;
import capital.scalable.agent.chat.repository.ChatOffsetRepository;
import capital.scalable.agent.chat.repository.ChatProviderRepository;
import capital.scalable.agent.chat.service.ChatProviderRegistryService.Provider;
import capital.scalable.agent.config.ChatProperties;

/**
 * Asks Telegram for questions and answers them.
 *
 * <p>The inbound half of the bridge, and deliberately the paranoid half. It answers exactly one
 * configured chat, because a bot token is a bearer secret and the sender allow-list is what stands
 * between a leaked one and someone reading a real brokerage account.
 *
 * <p>It computes nothing about the portfolio itself — every figure in a reply comes from the backend,
 * which gets them from the agent's own tools.
 *
 * <p>Failure is contained at every level that could otherwise stop the loop: one bad update does not
 * stall the queue, one crashed answer does not end the poll, a rejected format costs the markup rather
 * than the answer. A resident poller that exits looks exactly like one switched off, so it does not.
 */
@Slf4j
@RequiredArgsConstructor
public class ChatPollerService implements ChatBridgeStatusService, ChatProviderSwitchService {

	private final ChatProperties properties;

	private final TelegramClient telegram;

	private final ChatAuthorisationService authorisation;

	private final ChatProviderRegistryService providers;

	private final ChatOffsetRepository offsets;

	private final ChatConversationRepository conversations;

	private final ChatProviderRepository selections;

	private final ChatAuditService audit;

	private final ReplyExpiryService expiry;

	private final Supplier<SessionMode> sessionMode;

	private final boolean fixtures;

	private final Clock clock;

	private SessionMode cachedMode;

	private Instant cachedAt;

	/** Whether the token conflict has already been reported; see {@link #reportPollFailure}. */
	private boolean conflicted;

	/** Whether it has everything it needs to answer anyone at all. */
	@Override
	public boolean isUsable() {
		return unusableReason().isEmpty();
	}

	/**
	 * Why it cannot answer, or empty when it can.
	 *
	 * <p>The reason lives beside the condition rather than in the configuration that logs it. The
	 * two were separate — the same three checks in the same order, written twice — so a fourth
	 * requirement would have made the bridge refuse to start for a reason nothing could name.
	 */
	@Override
	public String unusableReason() {
		if (!this.properties.isEnabled()) {
			return "agent.chat.enabled is false";
		}
		if (!this.telegram.isConfigured()) {
			return "no bot token is configured";
		}
		if (!this.authorisation.isConfigured()) {
			return "no chat id is configured, so it would answer nobody";
		}
		return "";
	}

	/** Every provider's readiness as already known: a health read starts nothing. */
	@Override
	public Map<String, String> providerStatus() {
		return this.providers.reported();
	}

	/**
	 * The session mode stamped on every reply — checked, not assumed, and cached briefly.
	 *
	 * <p>A failed check reports {@code UNKNOWN}. Reporting the reassuring answer instead would put
	 * a verified-looking READ-ONLY badge on a reply where nothing was verified.
	 */
	SessionMode currentMode() {
		Instant now = Instant.now(this.clock);
		if (Objects.nonNull(this.cachedMode) && Objects.nonNull(this.cachedAt)
				&& within(this.cachedAt, now, this.properties.headerCache())) {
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
		this.cachedMode = Objects.isNull(mode) ? SessionMode.UNKNOWN : mode;
		this.cachedAt = now;
		return this.cachedMode;
	}

	/** Header plus formatted answer, ready to send; the header names the run that produced it. */
	String compose(String answer, Provider provider) {
		String body = TelegramMarkup.toHtml(TelegramMarkup.stripModeLine(answer));
		if (!this.properties.isHeaderShown()) {
			return body;
		}
		return (ChatHeaderService.render(currentMode(), provider.name(), provider.model(),
				this.fixtures) + "\n" + body).strip();
	}

	/** The control command that starts the user's read-only sign-in (rule 2). */
	static final String LOGIN = "/login";

	/** Null where no sign-in is wired, and then {@code /login} says so rather than guessing. */
	private ChatSignInService signIn;

	public void signInWith(ChatSignInService signIn) {
		this.signIn = signIn;
	}

	/**
	 * Starts the sign-in and replies with its link. No model is involved, exactly as for
	 * {@code /use}: whether a sign-in starts must never follow from the wording of a question.
	 */
	private boolean startSignIn(String chat, String text) {
		String reply = Objects.isNull(this.signIn)
				? "Sign-in isn't available here. Run it yourself: sc login --local-read-only"
				: this.signIn.start();
		String message = TelegramMarkup.toHtml(reply);
		this.audit.record(new ChatAuditService.Entry(UUID.randomUUID().toString(), true, chat,
				text, TelegramMarkup.htmlToPlain(message), currentMode().label(), null, null, null,
				0, AnswerBackendService.Usage.NONE), ChatAuditService.Attribution.NONE);
		return deliver(chat, message).delivered();
	}

	/** The control command that selects a provider: {@code /use} or {@code /use <name>}. */
	static final String SWITCH = "/use";

	/** The command itself, and never a question that merely mentions a provider. */
	static boolean isSwitchCommand(String text) {
		return text.equalsIgnoreCase(SWITCH) || text.regionMatches(true, 0, SWITCH + " ", 0, SWITCH.length() + 1);
	}

	/**
	 * The provider answering this chat: its stored choice while that still names a configured
	 * one, else the default. Best-effort like the conversation read — a store blip costs the
	 * choice for one answer, never the answer.
	 */
	Provider activeProvider(String chat) {
		String chosen = null;
		try {
			chosen = this.selections.read(chat).orElse(null);
		}
		catch (RuntimeException ex) {
			log.warn("The stored provider choice could not be read ({}); the default answers.",
					ex.getMessage());
		}
		if (Objects.nonNull(chosen)) {
			Optional<Provider> provider = this.providers.find(chosen);
			if (provider.isPresent()) {
				return provider.get();
			}
			log.warn("The stored provider choice \"{}\" is no longer configured; the default "
					+ "answers.", chosen);
		}
		return this.providers.defaultProvider();
	}

	private static String describe(Provider provider) {
		return provider.name() + " (" + provider.model() + ")";
	}

	private String available() {
		return "Available: " + String.join(", ", this.providers.names()) + ".";
	}

	private volatile boolean looping;

	/** The one chat the bridge answers, which the console's switch is for. */
	private String ownChat() {
		return Objects.toString(this.properties.id(), "").strip();
	}

	/** Set as the poll loop starts; without it a switch would be stored and nobody would answer. */
	public void started() {
		this.looping = true;
	}

	/** Why nothing would answer after a switch; empty when the loop runs. */
	private Optional<String> down() {
		if (!isUsable()) {
			return Optional.of("The chat bridge is off: " + unusableReason() + ".");
		}
		return this.looping ? Optional.empty() : Optional.of("The chat bridge is not running: its default "
				+ "provider " + this.providers.defaultName() + " could not start. Nothing was switched.");
	}

	@Override
	public List<Choice> choices() {
		if (!isUsable()) {
			return List.of();
		}
		String answering = activeProvider(ownChat()).name();
		return this.providers.names().stream().flatMap(name -> this.providers.find(name).stream())
				.map(each -> new Choice(each.name(), each.model(), each.name().equals(answering))).toList();
	}

	@Override
	public Optional<String> refusal(String provider) {
		return down().or(() -> refusal(activeProvider(ownChat()), provider));
	}

	@Override
	public Outcome use(String provider) {
		return down().map(why -> new Outcome(false, why)).orElseGet(() -> choose(ownChat(), provider));
	}

	/** Why this switch cannot happen, naming what is available; empty when it can. */
	private Optional<String> refusal(Provider current, String wanted) {
		if (wanted.equals(current.name())) {
			return Optional.of("Already answering with " + describe(current) + ".");
		}
		if (this.providers.find(wanted).isEmpty()) {
			return Optional.of("No provider named \"" + wanted + "\". " + available() + " Still answering "
					+ "with " + describe(current) + ".");
		}
		return this.providers.unavailableReason(wanted).map(reason -> "Can't switch to " + wanted + " — "
				+ reason + ". Still answering with " + describe(current) + ".");
	}

	/** A refused switch, or one the store would not take, leaves the current choice standing. */
	private Outcome choose(String chat, String wanted) {
		Provider current = activeProvider(chat);
		Optional<String> refused = refusal(current, wanted);
		if (refused.isPresent()) {
			return new Outcome(false, refused.get());
		}
		if (!rememberChoice(chat, wanted)) {
			return new Outcome(false, "Couldn't store the switch to " + wanted + ". Still answering with "
					+ describe(current) + ".");
		}
		// Severed, always: the stored pointer belongs to the previous provider, and no
		// provider is ever handed an id another one issued.
		forgetConversation(chat);
		return new Outcome(true, "Now answering with " + describe(this.providers.find(wanted).orElseThrow())
				+ ". The conversation starts fresh.");
	}

	/**
	 * Applies the control command and confirms what happened. No model is involved: which CLI
	 * answers is the last thing that should follow from the text of a question.
	 */
	private boolean switchProvider(String chat, String text) {
		Provider current = activeProvider(chat);
		String wanted = text.substring(SWITCH.length()).strip().toLowerCase(Locale.ROOT);
		Outcome outcome = wanted.isEmpty()
				? new Outcome(false, "Answering with " + describe(current) + ". " + available())
				: choose(chat, wanted);
		Provider answering = outcome.switched() ? this.providers.find(wanted).orElse(current) : current;
		String message = TelegramMarkup.toHtml(outcome.reply());
		this.audit.record(new ChatAuditService.Entry(UUID.randomUUID().toString(), true, chat,
				text, TelegramMarkup.htmlToPlain(message), currentMode().label(), null, null, null,
				0, AnswerBackendService.Usage.NONE),
				new ChatAuditService.Attribution(answering.name(), answering.model()));
		return deliver(chat, message).delivered();
	}

	/** Stores the choice; false when the store would not take it, so the reply can say so. */
	private boolean rememberChoice(String chat, String provider) {
		try {
			this.selections.write(chat, provider);
			return true;
		}
		catch (RuntimeException ex) {
			log.warn("The provider choice could not be stored ({}).", ex.getMessage());
			return false;
		}
	}

	/**
	 * Handle a single update.
	 *
	 * @return true when a reply was delivered
	 */
	public boolean handle(TelegramClient.Update update) {
		// Stripped once, here: the same normalised id must key the conversation, the audit rows
		// and the authorisation check, or one identity quietly becomes two.
		String chat = Objects.isNull(update.chatId()) ? "" : update.chatId().strip();
		String text = Objects.isNull(update.text()) ? "" : update.text().strip();

		ChatAuthorisationService.Decision decision = this.authorisation.decide(chat);
		if (!decision.authorised()) {
			// Recorded, not silently dropped: an unauthorised message is the first sign a token
			// has escaped, and discarding it quietly destroys that evidence.
			log.warn("Ignored a message from an unauthorised chat ({}).", decision.reason());
			this.audit.record(new ChatAuditService.Entry(UUID.randomUUID().toString(), false, chat,
					text, null, null, null, null, null, 0, AnswerBackendService.Usage.NONE),
					ChatAuditService.Attribution.NONE);
			return false;
		}
		if (text.isEmpty()) {
			return false;
		}
		// Recognised before any model is reached, and only from the authorised chat above.
		if (isSwitchCommand(text)) {
			return switchProvider(chat, text);
		}
		if (text.equalsIgnoreCase(LOGIN)) {
			return startSignIn(chat, text);
		}
		Provider provider = activeProvider(chat);
		ChatAuditService.Attribution by = new ChatAuditService.Attribution(provider.name(),
				provider.model());

		log.info("Question: {}", text.length() > 120 ? text.substring(0, 120) : text);

		// Recorded before the backend is called, not after delivery: an answer can take minutes,
		// and a process dying inside that window left no trace of the question at all.
		//
		// The session mode is left to the completion record — reading it here would put a broker
		// call in front of the answer.
		String exchangeId = UUID.randomUUID().toString();
		// Resolved before the receipt, not at the call below, so the receipt can name the session
		// the question is going to. A receipt is all an unfinished exchange leaves, and one that
		// cannot say which conversation it belonged to loses the question from that history.
		String resuming = resumableConversation(chat, provider);
		this.audit.record(new ChatAuditService.Entry(exchangeId, true, chat, text, null, null, null,
				resuming, null, 0, AnswerBackendService.Usage.NONE), by);

		long started = System.nanoTime();
		String error = null;
		String answer;
		String continuation = null;
		boolean degraded = false;
		List<String> refusals = List.of();
		AnswerBackendService.Usage usage = AnswerBackendService.Usage.NONE;
		try {
			// Asked per answer so a provider unavailable at boot — no sign-in file yet — can
			// become available without a restart. Not a re-check of one that already started:
			// the registry remembers that, so a CLI uninstalled mid-session fails at launch.
			String unavailable = this.providers.unavailableReason(provider.name()).orElse(null);
			if (Objects.nonNull(unavailable)) {
				throw new BackendException("the " + provider.name() + " provider is unavailable: "
						+ unavailable + ". Switch with " + SWITCH + " <name>; " + available());
			}
			AnswerBackendService.Answer produced = provider.backend().answer(text, resuming);
			answer = produced.text();
			usage = produced.usage();
			continuation = produced.resumeId();
			degraded = produced.degraded();
			refusals = produced.refusals();
		}
		catch (BackendException ex) {
			error = ex.getMessage();
			// A run that refused a tool and then failed still says which: the failure is often
			// the refusal's consequence, and this was the one path that dropped the names.
			refusals = ex.refusals();
			// A refusal whose fresh retry also failed: no answer, but the conversation is just
			// as gone, and the pointer below must still be forgotten.
			degraded = ex.isContinuityLost();
			answer = "⚠️ Couldn't answer that — " + ex.getMessage();
		}
		catch (RuntimeException ex) {
			// One bad answer must not end the loop, and the user must still hear something.
			error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
			log.warn("The backend failed: {}", error);
			answer = "⚠️ Something went wrong answering that. Check the server log.";
		}

		// A refused tool leaves a hole the model may have papered over. The reply says which
		// tool, so a complete-looking answer is never read as one.
		if (!refusals.isEmpty()) {
			answer = answer + "\n\n⚠️ Could not use `" + String.join("`, `", refusals) + "`"
					+ " — whatever that would have supplied is missing from this answer.";
		}
		String message = compose(answer, provider);

		// The session the exchange actually ran in: the run's own id when it reported one — the
		// resumed id unchanged, since resuming does not rename a session — and failing that the id
		// it was launched against, because a run that failed inside a conversation was still in it.
		//
		// Nothing at all once the resume was refused: the old id is provably wrong, and the fresh
		// retry that would have named a new one failed too.
		String sessionId = Objects.nonNull(continuation) ? continuation
				: degraded ? null : resuming;

		// Stored before it is sent, so an answer the agent produced is never one it cannot show it
		// produced — a crash between the two now costs the delivery, not the record of it.
		this.audit.record(new ChatAuditService.Entry(exchangeId, true, chat, text,
				TelegramMarkup.htmlToPlain(message), currentMode().label(), error, sessionId,
				degraded, Duration.ofNanos(System.nanoTime() - started).toMillis(), usage,
				refusals), by);

		// A refusal proved the stored pointer dead however the rest of this exchange goes —
		// forgotten now, or every question until the window closes re-pays the refused run.
		if (degraded) {
			forgetConversation(chat);
		}

		Delivery delivery = deliver(chat, message);
		if (Objects.nonNull(delivery.error())) {
			// A third record, and only on failure: the answer above says what the agent produced,
			// this says it never arrived. Without it the transcript reads as a delivered reply.
			this.audit.record(new ChatAuditService.Entry(exchangeId, true, chat, text,
					TelegramMarkup.htmlToPlain(message), currentMode().label(), delivery.error(),
					sessionId, degraded,
					Duration.ofNanos(System.nanoTime() - started).toMillis(),
					AnswerBackendService.Usage.NONE, refusals), by);
		}
		// Remembered once the user has seen the turn — a partly delivered answer counts, since
		// their follow-up will be about the part on their screen, not about the previous turn.
		if (delivery.delivered() || delivery.anySent()) {
			rememberConversation(chat, continuation, provider.name());
		}
		return delivery.delivered();
	}

	/**
	 * The one shared spelling of "is this moment still inside the window".
	 *
	 * <p>Negative elapsed time — a clock step, a snapshot restore, a foreign writer — reads as
	 * expired, never as inside every window including the zero one that means off.
	 */
	private static boolean within(Instant since, Instant now, Duration window) {
		Duration elapsed = Duration.between(since, now);
		return !elapsed.isNegative() && elapsed.compareTo(window) < 0;
	}

	/**
	 * The conversation a question arriving now would continue, or null to start fresh.
	 *
	 * <p>The window is measured from the last answer's delivery, not from its question, so a
	 * slow answer does not eat the window before the user has read it. A zero window resumes
	 * nothing, which is the off switch.
	 *
	 * <p>Guarded like the write below: an unreadable conversation is the same safe state as an
	 * expired one, and a store blip must never cost the answer itself.
	 */
	private String resumableConversation(String chat, Provider provider) {
		// A backend that cannot resume gets nothing to resume: the window is declared inactive
		// rather than applied to a pointer the backend would have to pretend to understand.
		if (!provider.backend().capabilities().resumes()) {
			return null;
		}
		try {
			Instant now = Instant.now(this.clock);
			return this.conversations.read(chat)
					// A posture change severs the conversation: a transcript held under the old
					// redaction setting cannot be retracted, so it must not be resumed under the new.
					.filter(conversation -> conversation.redacted() == this.properties.isRedacted())
					// So does a provider change: an id is meaningful only to the CLI that issued it.
					.filter(conversation -> provider.name().equals(conversation.provider()))
					.filter(conversation -> within(conversation.completedAt(), now,
							this.properties.sessionWindow()))
					.map(ChatConversationRepository.Conversation::resumeId)
					.orElse(null);
		}
		catch (RuntimeException ex) {
			log.warn("The stored conversation could not be read ({}); answering fresh.",
					ex.getMessage());
			return null;
		}
	}

	/**
	 * Drops a pointer the CLI has refused — best-effort, like the write below.
	 *
	 * <p>Without this a dead id outlives its refusal: the store has no expiry of its own, so the
	 * next question inside the window would resume it and pay the doubled run again.
	 */
	private void forgetConversation(String chat) {
		try {
			this.conversations.clear(chat);
		}
		catch (RuntimeException ex) {
			log.warn("The dead conversation could not be cleared ({}); the next question may "
					+ "retry it.", ex.getMessage());
		}
	}

	/**
	 * Stores where the conversation now stands, once the answer has been delivered.
	 *
	 * <p>Best-effort on purpose: the reply is already sent, and a store blip must cost the
	 * continuity of the next question, not the delivery of this one.
	 */
	private void rememberConversation(String chat, String resumeId, String provider) {
		if (Objects.isNull(resumeId)) {
			return;
		}
		try {
			this.conversations.write(chat, new ChatConversationRepository.Conversation(resumeId,
					Instant.now(this.clock), this.properties.isRedacted(), provider));
		}
		catch (RuntimeException ex) {
			log.warn("The conversation could not be stored ({}); the next question starts fresh.",
					ex.getMessage());
		}
	}

	/** @param anySent whether any part of the reply reached the chat, delivered fully or not */
	private record Delivery(boolean delivered, String error, boolean anySent) {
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
		boolean partlySent = false;
		try {
			this.expiry.schedule(chat, this.telegram.send(chat, outgoing, parseMode));
			return new Delivery(true, null, true);
		}
		catch (TelegramClient.PartialSendException ex) {
			this.expiry.schedule(chat, ex.sentIds());
			partlySent = !ex.sentIds().isEmpty();
			if (parseMode.isEmpty()) {
				log.warn("Reply failed: {}", ex.getMessage());
				return new Delivery(false, "reply failed: " + ex.getMessage(), partlySent);
			}
			retry = ex.unsent();
			log.warn("HTML reply refused ({}); retrying {} as plain text.", ex.getMessage(),
					ex.sentIds().isEmpty() ? "it" : "the rest");
		}
		catch (TelegramClient.TelegramException ex) {
			// The common shape of a refused reply: the first part is rejected, so nothing was sent
			// and there is no PartialSend to carry the remainder. Falling through to the generic
			// handler meant "can't parse entities" cost the whole answer, which the retry prevents.
			if (parseMode.isEmpty()) {
				log.warn("Reply failed: {}", ex.getMessage());
				return new Delivery(false, "reply failed: " + ex.getMessage(), false);
			}
			retry = message;
			log.warn("HTML reply refused ({}); retrying as plain text.", ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Reply failed: {}", ex.getMessage());
			return new Delivery(false, "reply failed: " + ex.getMessage(), false);
		}

		try {
			this.expiry.schedule(chat,
					this.telegram.send(chat, TelegramMarkup.htmlToPlain(retry), ""));
			return new Delivery(true, null, true);
		}
		catch (TelegramClient.PartialSendException ex) {
			this.expiry.schedule(chat, ex.sentIds());
			log.warn("Plain-text retry failed: {}", ex.getMessage());
			return new Delivery(false, "reply failed: " + ex.getMessage(),
					partlySent || !ex.sentIds().isEmpty());
		}
		catch (RuntimeException ex) {
			log.warn("Plain-text retry failed: {}", ex.getMessage());
			return new Delivery(false, "reply failed: " + ex.getMessage(), partlySent);
		}
	}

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
			// update threw out of the whole batch, the offset was never returned, and the same batch
			// came back forever — one bad update stalling the queue, which this guard exists to stop.
			try {
				highest = Math.max(highest, update.updateId() + 1);
				if (Objects.nonNull(update.chatId())) {   // null: an update that is no message
					// Stored before answering: a restart mid-answer must not ask it again.
					storeBeforeHandling(highest);
					handle(update);
				}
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
		// Memory first: everything below `next` is answered, and persisting before advancing meant
		// a store blip after an answer re-fetched and re-answered the same question — a fresh model
		// call and a duplicate reply on every backoff. The stored offset matters only to the next process.
		this.position = next;
		persist(next);
	}

	private void persist(long next) {
		if (Objects.isNull(this.persisted) || this.persisted != next) {
			this.offsets.write(next);
			this.persisted = next;
		}
	}

	private void storeBeforeHandling(long next) {
		try {
			persist(next);
		}
		catch (RuntimeException ex) {
			log.warn("The chat offset could not be stored before answering ({}).", ex.getMessage());
		}
	}

	private Long position;

	/** What the store last confirmed, so a failed write is retried on the next cycle. */
	private Long persisted;

	private long currentOffset() {
		if (Objects.nonNull(this.position)) {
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
			long resumed = this.telegram.getUpdates(-1).stream()
					.mapToLong(update -> update.updateId() + 1).max().orElse(0);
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
	 * <p>A 409 is not transient: Telegram allows one poller per token, so another instance holds it —
	 * commonly this agent still running on the other machine. Retrying cannot clear it, and repeating that
	 * every backoff turns an actionable fact into megabytes of identical lines. Announced once, then quiet.
	 */
	public void reportPollFailure(Throwable failure) {
		if (Objects.isNull(failure)) {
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
