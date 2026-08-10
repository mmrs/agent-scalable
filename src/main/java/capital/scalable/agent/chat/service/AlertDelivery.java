package capital.scalable.agent.chat.service;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.client.TelegramMarkup;
import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBand;

import lombok.extern.slf4j.Slf4j;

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
 * <p>That last one is the subtle half. {@code AlertJournal} persists before delivering precisely
 * so that a send failure loses a message rather than repeating it forever; letting the exception
 * escape would undo that intent by failing the cycle after it had already committed.
 */
@Slf4j
public class AlertDelivery {

	/**
	 * The first line of anything sent on request rather than by a rule.
	 *
	 * <p>Always present and always first, so the marker is visible in a notification preview —
	 * which truncates — rather than only once the message is opened.
	 */
	static final String TEST_MARKER = "🧪 TEST alert";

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
	public record Routing(Set<AlertKind> desktop, Set<AlertKind> telegram) {

		public Routing {
			desktop = Set.copyOf(desktop);
			telegram = Set.copyOf(telegram);
		}

		/** Every kind to both channels — the pre-routing behaviour, for tests that ignore it. */
		public static Routing all() {
			return new Routing(EnumSet.allOf(AlertKind.class), EnumSet.allOf(AlertKind.class));
		}
	}

	private final TelegramClient telegram;

	private final ChatAuthorisation authorisation;

	private final AlertText text;

	private final String chatId;

	private final String currency;

	private final capital.scalable.agent.platform.DesktopNotifier desktop;

	private final boolean offline;

	private final Routing routing;

	public AlertDelivery(TelegramClient telegram, ChatAuthorisation authorisation, AlertText text,
			String chatId, String currency,
			capital.scalable.agent.platform.DesktopNotifier desktop) {
		this(telegram, authorisation, text, chatId, currency, desktop, false, Routing.all());
	}

	public AlertDelivery(TelegramClient telegram, ChatAuthorisation authorisation, AlertText text,
			String chatId, String currency,
			capital.scalable.agent.platform.DesktopNotifier desktop, boolean offline) {
		this(telegram, authorisation, text, chatId, currency, desktop, offline, Routing.all());
	}

	/**
	 * @param offline true when the broker is reading fixtures. Remote channels stay hermetic
	 *     then, as the retired system's dispatch did: a fixture SELL on a real phone is
	 *     indistinguishable from a live one, and it has happened. Desktop banners still show —
	 *     they are the developer's own screen, and offline is exactly when they are debugging.
	 */
	public AlertDelivery(TelegramClient telegram, ChatAuthorisation authorisation, AlertText text,
			String chatId, String currency,
			capital.scalable.agent.platform.DesktopNotifier desktop, boolean offline,
			Routing routing) {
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
	 * <p>A second channel, not a fallback: the previous system delivered to both and the port had
	 * only Telegram, so a machine with no bot token configured alerted nowhere at all while
	 * appearing to work. It never throws and its result is not reported — a notification that did
	 * not appear must not fail a cycle, and on a platform with no notifier it is a no-op rather
	 * than an error.
	 */
	private void notifyDesktop(LocalAlertText.Banner banner) {
		try {
			this.desktop.notify(banner.title(), banner.body(), banner.group());
		}
		catch (RuntimeException ex) {
			// Contained for the same reason as a failed send: the state is already committed.
		}
	}

	/**
	 * Sends an alert as HTML, falling back to plain text if Telegram refuses the markup.
	 *
	 * <p>Every alert body is built as HTML — {@code <b>} around the figures that matter — and the
	 * bare {@code sendMessage} sends under no parse mode at all, so the tags arrived as literal
	 * text. The fallback is the same trade the chat bridge makes: an unformatted alert is worth
	 * more than a refused one, and a name carrying an unescaped character must not cost the whole
	 * message.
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
	 * <p>The verdict's own figures are real. The alert <em>history</em> — the reading when this
	 * holding last spoke, and whether this is a new extreme — does not exist until a cycle has run,
	 * so a caller wanting to see the full card has to supply it. That makes the card partly
	 * synthetic, which is exactly why it carries a marker: a message on a phone that cannot be told
	 * apart from a live alert is worse than no sample at all.
	 */
	public Result deliverSample(Verdict verdict, java.math.BigDecimal previousPercent,
			boolean newHigh, boolean newLow) {
		LocalAlertText.Banner banner = LocalAlertText.forVerdict(verdict, this.currency,
				previousPercent);
		notifyDesktop(new LocalAlertText.Banner(TEST_MARKER + " · " + banner.title(),
				banner.body(), banner.group() + ".test"));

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
	 * A message about the agent itself rather than about a holding.
	 *
	 * <p>Goes through the same configured-and-authorised checks as every other alert: a health
	 * notice is still account-adjacent, and must not be the one message that reaches an
	 * unauthorised chat.
	 */
	public Result notifyOperational(String message) {
		if (message == null || message.isBlank() || this.offline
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
	public Result deliverEarnings(List<capital.scalable.agent.schedule.model.EarningsHit> hits) {
		if (hits.isEmpty()) {
			return new Result(0, 0);
		}
		if (this.routing.desktop().contains(AlertKind.EARNINGS)) {
			hits.forEach(hit -> notifyDesktop(LocalAlertText.forEarnings(hit)));
		}

		if (!this.routing.telegram().contains(AlertKind.EARNINGS)
				|| this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		int sent = 0;
		int failed = 0;
		for (capital.scalable.agent.schedule.model.EarningsHit hit : hits) {
			try {
				sendAlert(EarningsText.forHit(hit));
				sent++;
			}
			catch (RuntimeException ex) {
				failed++;
			}
		}
		return new Result(sent, failed);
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
	 */
	public Result deliverNoEarnings(String horizon, int candidates) {
		if (!this.routing.telegram().contains(AlertKind.EARNINGS)
				|| this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		try {
			sendAlert(EarningsText.forNone(horizon, candidates));
			return new Result(1, 0);
		}
		catch (RuntimeException ex) {
			return new Result(0, 1);
		}
	}

	/**
	 * A built report, sent as a file.
	 *
	 * <p>Not subject to {@code redact}: that flag reduces what a <em>card</em> says because a card
	 * arrives unbidden on a lock screen. A report is asked for by name, and a redacted one would be
	 * a report with its subject removed. The caller supplies the path — the archive resolves it, so
	 * a chat answer names a kind and never a file.
	 */
	public Result deliverReport(java.nio.file.Path file, String caption) {
		if (this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		try {
			this.telegram.sendDocument(this.chatId, file, caption);
			return new Result(1, 0);
		}
		catch (RuntimeException ex) {
			// Logged, not merely counted. A failed count tells the caller that nothing arrived and
			// nothing about why, which is the state this very method was debugged from: the file
			// sent by hand and refused by the agent, with no record of what Telegram said.
			log.warn("report {} was not delivered: {}", file.getFileName(), ex.getMessage());
			return new Result(0, 1);
		}
	}

	/** Watchlist moves, which carry no position and so are never redacted for amount. */
	public Result deliverMoves(List<WatchBand.Move> moves) {
		if (moves.isEmpty()) {
			return new Result(0, 0);
		}
		// The desktop banner does not depend on Telegram being configured. Gating it on the chat
		// destination is how the port ended up with a machine that alerted nowhere.
		if (this.routing.desktop().contains(AlertKind.WATCH)) {
			moves.forEach(move -> notifyDesktop(LocalAlertText.forMove(move, this.currency)));
		}

		if (!this.routing.telegram().contains(AlertKind.WATCH)
				|| this.offline || !this.telegram.isConfigured()
				|| !this.authorisation.decide(this.chatId).authorised()) {
			return new Result(0, 0);
		}
		int sent = 0;
		int failed = 0;
		for (WatchBand.Move move : moves) {
			try {
				sendAlert(this.text.forMove(move));
				sent++;
			}
			catch (RuntimeException ex) {
				// Contained, but never silent: the anchor is already committed, so this move will
				// not announce itself again — the log line is the only trace it existed.
				log.warn("watch move for {} was not delivered and will not be re-sent",
						move.isin(), ex);
				failed++;
			}
		}
		return new Result(sent, failed);
	}

	public Result deliver(List<capital.scalable.agent.schedule.model.Announcement> verdicts) {
		if (verdicts.isEmpty()) {
			return new Result(0, 0);
		}
		verdicts.stream()
				.filter(announcement -> this.routing.desktop().contains(kindOf(announcement)))
				.forEach(announcement -> notifyDesktop(LocalAlertText.forVerdict(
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
		for (capital.scalable.agent.schedule.model.Announcement announcement : verdicts) {
			if (!this.routing.telegram().contains(kindOf(announcement))) {
				continue;
			}
			try {
				sendAlert(this.text.forVerdict(announcement.verdict(), this.currency,
						announcement.previousPercent(), announcement.newHigh(),
						announcement.newLow()));
				sent++;
			}
			catch (RuntimeException ex) {
				// Contained on purpose. The alert state is already committed, so failing the
				// cycle here would achieve nothing except making the next run look overdue.
				// Logged because committed-then-unsent is exactly the alert that never returns:
				// without this line a Telegram outage erases alerts with no trace at all.
				log.warn("{} alert for {} was not delivered and will not be re-sent",
						announcement.verdict().action(), announcement.verdict().isin(), ex);
				failed++;
			}
		}
		return new Result(sent, failed);
	}

	/** Announcements carry only actionable verdicts, so the action is always a routable kind. */
	private static AlertKind kindOf(capital.scalable.agent.schedule.model.Announcement announcement) {
		return AlertKind.valueOf(announcement.verdict().action().name());
	}
}
