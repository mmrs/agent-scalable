package capital.scalable.agent.chat.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.time.Duration;
import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import java.util.Queue;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.client.TelegramMarkup;
import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.platform.service.DesktopNotifierService;
import capital.scalable.agent.push.service.BrowserPushService;
import capital.scalable.agent.schedule.model.Announcement;
import capital.scalable.agent.schedule.model.EarningsHit;
import capital.scalable.agent.schedule.model.EarningsReaction;

import org.springframework.util.StringUtils;
import java.util.stream.Collectors;

/**
 * Sends what the cycle decided to say.
 *
 * <p>Three properties, each already enforced somewhere else and composed here:
 *
 * <ul>
 * <li>only the configured chat is written to, so a leaked token cannot redirect alerts;
 * <li>text is redacted unless configured otherwise, so a lock screen shows no amounts;
 * <li>a delivery failure never propagates — the state was already recorded, and throwing here
 * would fail a cycle whose work is done.
 * </ul>
 *
 * <p>That last one is the subtle half. {@code AlertJournalService} persists before delivering precisely
 * so that a send failure loses a message rather than repeating it forever; letting the exception
 * escape would undo that intent by failing the cycle after it had already committed.
 */
@Slf4j
public class AlertDeliveryService {

	/** Longer than a push request's own timeout, so the answer is normally in by then. */
	private static final Duration PUSH_WAIT = Duration.ofSeconds(20);

	/** Reminders shown on the desktop while another channel still owes them, by group and title. */
	private final Set<String> raisedWhileOwed = ConcurrentHashMap.newKeySet();

	/** Verdict and watch messages Telegram did not take; lost at a restart. */
	private final Queue<String> owed = new ConcurrentLinkedQueue<>();

	static final String DELAYED = "⏱ Delayed: Telegram did not take this when it was raised.\n";

	/**
	 * The first line of anything sent on request rather than by a rule.
	 *
	 * <p>Always present and always first, so the marker is visible in a notification preview —
	 * which truncates — rather than only once the message is opened.
	 */
	static final String TEST_MARKER = "🧪 TEST alert";

	/**
	 * What became of one reminder.
	 *
	 * <p>Three outcomes rather than a count, because two of them used to look identical: a channel
	 * deliberately not carrying reminders and a send that threw both reported "nothing sent".
	 *
	 * <p>A caller retrying failures therefore retried a configuration decision every minute for
	 * the whole grace window.
	 */
	public enum Delivery {

		/** Reached the user, on either channel. */
		SENT,

		/** Deliberately not carried: unrouted, offline, unconfigured or unauthorised chat. */
		SUPPRESSED,

		/** Tried and threw. Worth retrying while the window is open. */
		FAILED
	}

	/** What a delivery attempt achieved. */
	public record Result(int sent, int failed) {

		public boolean isComplete() {
			return this.failed == 0;
		}
	}

	/**
	 * Which rule-driven kinds each channel receives. A kind reaches a channel only if named —
	 * the retired system's per-channel {@code kinds}, restored. On-request messages (samples,
	 * reports, health notices) bypass this: something asked for is not something to filter.
	 */
	public record Routing(Set<AlertKind> desktop, Set<AlertKind> telegram, Set<AlertKind> browser) {

		public Routing {
			desktop = Set.copyOf(desktop);
			telegram = Set.copyOf(telegram);
			browser = Set.copyOf(browser);
		}

		/** Desktop and Telegram only, as before the browser channel. */
		public Routing(Set<AlertKind> desktop, Set<AlertKind> telegram) {
			this(desktop, telegram, Set.of());
		}

		/** Every kind to every channel — the pre-routing behaviour, for tests that ignore it. */
		public static Routing all() {
			return new Routing(EnumSet.allOf(AlertKind.class), EnumSet.allOf(AlertKind.class),
					EnumSet.allOf(AlertKind.class));
		}
	}

	private final TelegramClient telegram;

	private final ChatAuthorisationService authorisation;

	private final AlertTextService text;

	private final String chatId;

	private final String currency;

	private final DesktopNotifierService desktop;

	private final boolean offline;

	/** Asked on every alert, so a routing change in the settings applies to the next one. */
	private final Supplier<Routing> routing;

	/** The subscribed browsers; null until wired, and then off until keys are configured. */
	private BrowserPushService browser;

	public AlertDeliveryService(TelegramClient telegram, ChatAuthorisationService authorisation, AlertTextService text,
			String chatId, String currency,
			DesktopNotifierService desktop) {
		this(telegram, authorisation, text, chatId, currency, desktop, false, Routing.all());
	}

	public AlertDeliveryService(TelegramClient telegram, ChatAuthorisationService authorisation, AlertTextService text,
			String chatId, String currency,
			DesktopNotifierService desktop, boolean offline) {
		this(telegram, authorisation, text, chatId, currency, desktop, offline, Routing.all());
	}

	/**
	 * @param offline true when the broker is reading fixtures. Remote channels stay hermetic then:
	 *     a fixture SELL on a real phone is indistinguishable from a live one, and it has happened.
	 *     Desktop banners still show — that is the developer's own screen, mid-debugging.
	 */
	public AlertDeliveryService(TelegramClient telegram, ChatAuthorisationService authorisation, AlertTextService text,
			String chatId, String currency,
			DesktopNotifierService desktop, boolean offline,
			Routing routing) {
		this(telegram, authorisation, text, chatId, currency, desktop, offline, () -> routing);
	}

	public AlertDeliveryService(TelegramClient telegram, ChatAuthorisationService authorisation, AlertTextService text,
			String chatId, String currency,
			DesktopNotifierService desktop, boolean offline,
			Supplier<Routing> routing) {
		this.telegram = telegram;
		this.authorisation = authorisation;
		this.text = text;
		this.chatId = chatId;
		this.offline = offline;
		this.currency = currency;
		this.desktop = desktop;
		this.routing = routing;
	}

	/**
	 * The banner on the user's own screen, which carries what Telegram's does not.
	 *
	 * <p>A second channel, not a fallback: the previous system delivered to both and the port had only
	 * Telegram, so a machine with no bot token alerted nowhere while appearing to work. It never throws
	 * and its result is not reported — a notification that did not appear must not fail a cycle.
	 */
	private void notifyDesktop(LocalAlertTextService.Banner banner) {
		try {
			this.desktop.notify(banner.title(), banner.body(), banner.group());
		}
		catch (RuntimeException ex) {
			// Contained for the same reason as a failed send: the state is already committed.
		}
	}

	/** Adds the browsers that turned notifications on in the console as a channel. */
	public void pushToBrowsers(BrowserPushService browser) {
		this.browser = browser;
	}

	/**
	 * The browser notification: title and body.
	 *
	 * <p>A verdict's body comes from {@link LocalAlertTextService#forBrowser}, never the desktop
	 * banner: it lands on lock screens, so no share count or euro P/L. Remote, so a fixture run sends
	 * none, and like every other channel it never throws.
	 */
	private boolean notifyBrowser(AlertKind kind, LocalAlertTextService.Banner banner) {
		if (Objects.isNull(this.browser) || !this.browser.isConfigured() || this.offline) {
			return false;
		}
		try {
			this.browser.notify(kind, banner.title(), banner.body(), banner.group(), banner.isin());
			return true;
		}
		catch (RuntimeException ex) {
			return false;
		}
	}

	/** Whether somebody would see it: a browser that is subscribed, takes the kind and is not paused. */
	private boolean isTakenByABrowser(AlertKind kind) {
		try {
			return Objects.nonNull(this.browser) && this.browser.isTaken(kind);
		}
		catch (RuntimeException ex) {
			return false;
		}
	}

	/** Which channels each kind of alert goes to, as configured right now. */
	public Routing routing() {
		return this.routing.get();
	}

	/**
	 * Sends an alert as HTML, falling back to plain text if Telegram refuses the markup.
	 *
	 * <p>Every alert body is built as HTML — {@code <b>} around the figures that matter — and the bare
	 * {@code sendMessage} sends under no parse mode, so the tags arrived as literal text. The fallback is
	 * the chat bridge's trade: an unformatted alert beats one refused over a stray character in a name.
	 *
	 * <p>A timeout is retried too: an alert seen twice beats one lost, and nothing sends it again later.
	 */
	private void sendAlert(String text) {
		try {
			this.telegram.send(this.chatId, text, "HTML");
		}
		catch (TelegramClient.PartialSendException ex) {
			// Only what did not arrive: retrying the whole text would duplicate every chunk
			// already on the phone. send() wraps every failure this way — unsent() is the full
			// text when nothing got through — so this is the branch that actually runs.
			this.telegram.send(this.chatId, TelegramMarkup.htmlToPlain(ex.unsent()), "");
		}
		catch (TelegramClient.TelegramException ex) {
			// Belt for a TelegramException that is not a PartialSend — nothing was sent.
			this.telegram.send(this.chatId, TelegramMarkup.htmlToPlain(text), "");
		}
	}

	/**
	 * One alert sent on request, marked as such.
	 *
	 * <p>The verdict's own figures are real; the alert <em>history</em> — the reading when this holding
	 * last spoke, and whether this is a new extreme — does not exist until a cycle has run, so a caller
	 * must supply it. Hence the marker: a sample indistinguishable from a live alert is worse than none.
	 */
	public Result deliverSample(Verdict verdict, BigDecimal previousPercent,
			boolean newHigh, boolean newLow) {
		LocalAlertTextService.Banner banner = LocalAlertTextService.forVerdict(verdict, this.currency,
				previousPercent);
		LocalAlertTextService.Banner marked = new LocalAlertTextService.Banner(
				TEST_MARKER + " · " + banner.title(), banner.body(), banner.group() + ".test");
		// Not filtered by kind, but the desktop has no switch besides its kinds: none is off.
		if (!routing().desktop().isEmpty()) {
			notifyDesktop(marked);
		}
		LocalAlertTextService.Banner remote = LocalAlertTextService.forBrowser(verdict, this.currency,
				previousPercent);
		notifyBrowser(null, new LocalAlertTextService.Banner(TEST_MARKER + " · " + remote.title(),
				remote.body(), remote.group() + ".test", remote.isin()));

		if (this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		try {
			sendAlert(TEST_MARKER + "\n"
					+ this.text.forVerdict(verdict, this.currency, previousPercent, newHigh,
							newLow));
			return new Result(1, 0);
		}
		catch (RuntimeException ex) {
			return new Result(0, 1);
		}
	}

	/**
	 * An operational message that carries its own HTML.
	 *
	 * <p>The same gates and the same containment as {@link #notifyOperational(String)} — what
	 * differs is the parse mode, and the plain-text fallback {@link #sendAlert} already has: a
	 * notice Telegram refuses over its markup must still arrive, unformatted.
	 */
	public Result notifyOperationalHtml(String message) {
		if (!StringUtils.hasText(message) || this.offline
				|| !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		try {
			sendAlert(message);
			return new Result(1, 0);
		}
		catch (RuntimeException ex) {
			// Never rethrown, for the reason notifyOperational gives.
			return new Result(0, 1);
		}
	}

	/**
	 * A message about the agent itself rather than about a holding.
	 *
	 * <p>Goes through the same configured-and-authorised checks as every other alert: a health
	 * notice is still account-adjacent, and must not be the one message that reaches an
	 * unauthorised chat.
	 */
	public Result notifyOperational(String message) {
		if (!StringUtils.hasText(message) || this.offline
				|| !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		try {
			this.telegram.sendMessage(this.chatId, message);
			return new Result(1, 0);
		}
		catch (RuntimeException ex) {
			// Never rethrown. A failure to report a failure must not become a second failure.
			return new Result(0, 1);
		}
	}

	/**
	 * The scheduled earnings digest — one card per instrument reporting, as the retired system
	 * sent it.
	 *
	 * <p>Same two channels and the same containment as every other alert. Unlike a verdict there is
	 * no journal to commit first: the digest keeps no state, so a lost card is re-sent by the next
	 * slot rather than lost for good.
	 */
	public Result deliverEarnings(List<EarningsHit> hits) {
		if (hits.isEmpty()) {
			return new Result(0, 0);
		}
		if (routing().desktop().contains(AlertKind.EARNINGS)) {
			hits.forEach(hit -> notifyDesktop(LocalAlertTextService.forEarnings(hit)));
		}
		if (routing().browser().contains(AlertKind.EARNINGS)) {
			hits.forEach(hit -> notifyBrowser(AlertKind.EARNINGS, LocalAlertTextService.forEarnings(hit)));
		}

		if (!routing().telegram().contains(AlertKind.EARNINGS)
				|| this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		int sent = 0;
		int failed = 0;
		for (EarningsHit hit : hits) {
			try {
				sendAlert(EarningsTextService.forHit(hit));
				sent++;
			}
			catch (RuntimeException ex) {
				failed++;
			}
		}
		return new Result(sent, failed);
	}

	/**
	 * The digest's morning block of reaction windows that closed at the last session.
	 *
	 * <p>Telegram only, on the earnings route: it is part of the digest, and a banner per morning
	 * would interrupt for figures nobody acts on before the open.
	 */
	public Result deliverEarningsReactions(List<EarningsReaction> reactions) {
		if (reactions.isEmpty() || !routing().telegram().contains(AlertKind.EARNINGS)
				|| this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		try {
			sendAlert(EarningsTextService.forReactions(reactions));
			return new Result(1, 0);
		}
		catch (RuntimeException ex) {
			return new Result(0, 1);
		}
	}

	/**
	 * Something the user asked to be told, at the moment they asked to be told it.
	 *
	 * <p>Routed on its own kind, so a channel can carry reminders without the daily digest. The
	 * text arrives already built and already honest about lateness, delivery count and a moved
	 * date — this only decides where it goes.
	 *
	 * @param banner the desktop form, or null to leave the laptop out of it
	 */
	public Delivery deliverReminder(String text, LocalAlertTextService.Banner banner) {
		boolean toTelegram = routing().telegram().contains(AlertKind.REMINDER)
				&& !this.offline && this.telegram.isConfigured()
				&& this.authorisation.decide(this.chatId).authorised();
		boolean sent = toTelegram && isSent(text);
		boolean toBrowser = Objects.nonNull(banner) && routing().browser().contains(AlertKind.REMINDER)
				&& !this.offline && isTakenByABrowser(AlertKind.REMINDER);
		sent |= toBrowser && isShownByABrowser(AlertKind.REMINDER, banner);
		boolean owed = !sent && (toTelegram || toBrowser);
		// A banner the user saw is a delivery with no other channel in the picture. A reminder still
		// owed to one is tried again each tick, so its banner is raised on the first try alone.
		if (Objects.nonNull(banner) && routing().desktop().contains(AlertKind.REMINDER)) {
			if (this.raisedWhileOwed.add(banner.group() + "|" + banner.title())) {
				notifyDesktop(banner);
			}
			sent = !owed;
		}
		if (owed) {
			return Delivery.FAILED;
		}
		if (Objects.nonNull(banner)) {
			this.raisedWhileOwed.remove(banner.group() + "|" + banner.title());
		}
		return sent ? Delivery.SENT : Delivery.SUPPRESSED;
	}

	private boolean isSent(String text) {
		try {
			sendAlert(text);
			return true;
		}
		catch (RuntimeException ex) {
			return false;
		}
	}

	/** Waits for the push services' own answers, so a push none of them took is not called sent. */
	private boolean isShownByABrowser(AlertKind kind, LocalAlertTextService.Banner banner) {
		try {
			return this.browser.notify(kind, banner.title(), banner.body(), banner.group(), banner.isin())
					.get(PUSH_WAIT.toSeconds(), TimeUnit.SECONDS) > 0;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		}
		catch (ExecutionException | TimeoutException | RuntimeException ex) {
			return false;
		}
	}

	/**
	 * The digest's "nothing today", sent rather than merely logged.
	 *
	 * <p>Silence is ambiguous: an empty calendar, a broker read that failed, a scheduler that slept
	 * through its slot and a bot that is simply not running all look identical on a phone. One line
	 * separates them, and the slot is a handful a day rather than a stream.
	 *
	 * <p>Telegram only, deliberately. The desktop banner exists to interrupt; a daily "nothing to
	 * report" that interrupts is the kind of notification people learn to dismiss unread, which
	 * costs the alerts that do matter.
	 *
	 * @param small names that do report but moved too little to card; then that is what is said
	 */
	public Result deliverNoEarnings(String horizon, int candidates, int small) {
		if (!routing().telegram().contains(AlertKind.EARNINGS)
				|| this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		try {
			sendAlert(small > 0 ? EarningsTextService.forSmall(horizon, small)
					: EarningsTextService.forNone(horizon, candidates));
			return new Result(1, 0);
		}
		catch (RuntimeException ex) {
			return new Result(0, 1);
		}
	}

	/**
	 * Instruments the market-data provider has started refusing.
	 *
	 * <p>Unrouted, like a report or a health notice: this is not a rule firing on a price, it is
	 * the agent saying part of its own coverage went dark. Filtering it by alert kind would let
	 * someone silence earnings cards and never learn the calendar had stopped seeing a holding.
	 */
	public Result deliverCoverageGap(List<String> symbols) {
		if (symbols.isEmpty() || this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		try {
			sendAlert("⚠️ <b>Earnings coverage lost</b>\n"
					+ "No earnings data can be fetched for: " + escaped(symbols)
					+ "\nSet a symbol the provider serves with <code>instrument_override</code>"
					+ " — a US-listed line usually works where a home-exchange one does not.");
			return new Result(1, 0);
		}
		catch (RuntimeException ex) {
			log.warn("coverage-gap notice was not delivered: {}", ex.getMessage());
			return new Result(0, 1);
		}
	}

	/** Symbols are alphanumeric with dots today, but nothing guarantees the next one will be. */
	private static String escaped(List<String> symbols) {
		return symbols.stream()
				.map(symbol -> symbol.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
				.collect(Collectors.joining(", "));
	}

	/** Watchlist moves, which carry no position and so are never redacted for amount. */
	public Result deliverMoves(List<WatchBandService.Move> moves) {
		if (moves.isEmpty()) {
			return new Result(0, 0);
		}
		// The desktop banner does not depend on Telegram being configured. Gating it on the chat
		// destination is how the port ended up with a machine that alerted nowhere.
		if (routing().desktop().contains(AlertKind.WATCH)) {
			moves.forEach(move -> notifyDesktop(LocalAlertTextService.forMove(move, this.currency)));
		}
		if (routing().browser().contains(AlertKind.WATCH)) {
			moves.forEach(move -> notifyBrowser(AlertKind.WATCH, LocalAlertTextService.forBrowser(move, this.currency)));
		}

		if (!routing().telegram().contains(AlertKind.WATCH)
				|| this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		int sent = 0;
		int failed = 0;
		for (WatchBandService.Move move : moves) {
			String message = null;
			try {
				message = this.text.forMove(move);
				sendAlert(message);
				sent++;
			}
			catch (RuntimeException ex) {
				// The anchor is already committed, so only the owed queue can send it again.
				owe(message);
				log.warn("watch move for {} was not delivered", move.isin(), ex);
				failed++;
			}
		}
		return new Result(sent, failed);
	}

	private void owe(String message) {
		if (Objects.nonNull(message)) {
			this.owed.add(message);
		}
	}

	/** Sends what Telegram did not take, oldest first, stopping at the first that fails again. */
	public void flushOwed() {
		for (String message = this.owed.peek(); Objects.nonNull(message); message = this.owed.peek()) {
			try {
				sendAlert(DELAYED + message);
			}
			catch (TelegramClient.TelegramException ex) {
				// A refusal that will repeat must not block the ones behind it.
				if (ex.errorCode() < 400 || ex.errorCode() >= 500 || ex.errorCode() == 429) {
					return;
				}
				log.warn("Telegram refused a delayed alert for good; dropped: {}", ex.getMessage());
			}
			catch (RuntimeException ex) {
				return;
			}
			this.owed.poll();
		}
	}

	public Result deliver(List<Announcement> verdicts) {
		if (verdicts.isEmpty()) {
			return new Result(0, 0);
		}
		verdicts.stream()
				.filter(announcement -> routing().desktop().contains(kindOf(announcement)))
				.forEach(announcement -> notifyDesktop(LocalAlertTextService.forVerdict(
						announcement.verdict(), this.currency, announcement.previousPercent(),
						announcement.runEvidence())));
		verdicts.stream()
				.filter(announcement -> routing().browser().contains(kindOf(announcement)))
				.forEach(announcement -> notifyBrowser(kindOf(announcement), LocalAlertTextService.forBrowser(
						announcement.verdict(), this.currency, announcement.previousPercent())));

		if (this.offline || !this.telegram.isConfigured()) {
			return new Result(0, 0);
		}
		// The destination is checked, not trusted: alerts go to the configured chat or nowhere.
		if (!this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}

		int sent = 0;
		int failed = 0;
		for (Announcement announcement : verdicts) {
			if (!routing().telegram().contains(kindOf(announcement))) {
				continue;
			}
			String message = null;
			try {
				message = this.text.forVerdict(announcement.verdict(), this.currency,
						announcement.previousPercent(), announcement.newHigh(),
						announcement.newLow(), announcement.runEvidence());
				sendAlert(message);
				sent++;
			}
			catch (RuntimeException ex) {
				// Contained on purpose: the alert state is already committed, so failing the
				// cycle would only make the next run look overdue. The owed queue sends it.
				owe(message);
				log.warn("{} alert for {} was not delivered",
						announcement.verdict().action(), announcement.verdict().isin(), ex);
				failed++;
			}
		}
		return new Result(sent, failed);
	}

	/** Announcements carry only actionable verdicts, so the action is always a routable kind. */
	private static AlertKind kindOf(Announcement announcement) {
		return AlertKind.valueOf(announcement.verdict().action().name());
	}
}
