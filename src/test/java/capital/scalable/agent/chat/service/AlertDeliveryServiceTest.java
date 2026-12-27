package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.platform.service.DesktopNotifierService;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.push.service.BrowserPushService;
import capital.scalable.agent.schedule.model.Announcement;
import capital.scalable.agent.schedule.model.EarningsHit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Where authorisation, redaction and the persist-first ordering have to compose.
 */
class AlertDeliveryServiceTest {

	/** Wraps verdicts as they arrive from a cycle, with no prior reading and no extreme. */
	private static List<Announcement> announce(
			Verdict... verdicts) {
		return Arrays.stream(verdicts)
				.map(Announcement::of).toList();
	}

	private static final String MINE = "123456789";

	/** Records what would have been sent, and fails on demand. */
	private static final class RecordingTelegram extends TelegramClient {

		private final List<String> sent = new ArrayList<>();

		private boolean failing;

		private RecordingTelegram(boolean failing) {
			super("token", Duration.ofSeconds(1));
			this.failing = failing;
		}

		private final List<String> parseModes = new ArrayList<>();

		// send() rather than sendMessage(): sendMessage delegates to it, so overriding the
		// delegate catches both callers. Stubbing sendMessage alone is what let every alert go
		// out under no parse mode with its HTML tags showing, for as long as it did.
		@Override
		public List<Long> send(String chatId, String text, String parseMode) {
			if (this.failing) {
				throw new TelegramException("sendMessage could not be reached");
			}
			this.sent.add(chatId + "|" + text);
			this.parseModes.add(parseMode);
			return List.of(1L);
		}
	}

	private static Verdict verdict() {
		return new Verdict("US0378331005", "Apple", "AAPL", Action.SELL, false,
				new BigDecimal("12"), new BigDecimal("292.40"), new BigDecimal("259.19"),
				new BigDecimal("3508.80"), new BigDecimal("398.52"), new BigDecimal("12.8"),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	private static AlertDeliveryService delivery(RecordingTelegram telegram, String chatId) {
		return new AlertDeliveryService(telegram, new ChatAuthorisationService(MINE), new AlertTextService(),
				chatId, "EUR", silentNotifier());
	}

	/**
	 * A notifier that cannot raise anything.
	 *
	 * <p>UNKNOWN has no notifier command, so the desktop channel is a no-op here rather than a
	 * mock — the tests below are about what reaches Telegram, and a banner popping on the build
	 * machine would be a side effect of running them.
	 */
	static DesktopNotifierService silentNotifier() {
		return new DesktopNotifierService(
				Platform.UNKNOWN,
				Duration.ofSeconds(1));
	}

	@Test
	@DisplayName("alerts reach the configured chat")
	void sendsToConfiguredChat() {
		RecordingTelegram telegram = new RecordingTelegram(false);

		AlertDeliveryService.Result result = delivery(telegram, MINE).deliver(announce(verdict()));

		assertThat(result.sent()).isEqualTo(1);
		assertThat(telegram.sent).singleElement().satisfies(entry ->
				assertThat(entry).startsWith(MINE + "|"));
	}

	@Test
	@DisplayName("a destination that is not the configured chat receives nothing")
	void refusesOtherDestinations() {
		// A leaked token must not be able to redirect alerts somewhere else.
		RecordingTelegram telegram = new RecordingTelegram(false);

		AlertDeliveryService.Result result = delivery(telegram, "999").deliver(announce(verdict()));

		assertThat(result.sent()).isZero();
		assertThat(telegram.sent).isEmpty();
	}

	@Test
	@DisplayName("an operational notice reaches the configured chat")
	void operationalNoticeIsDelivered() {
		// The delivery path for the monitor-down alarm. It was only ever overridden in the alarm
		// test, so a broken implementation here would have been silent while that test passed.
		//
		// The alarm would fire into nothing and the symptom is an absence of messages, which is
		// what the alarm exists to distinguish from.
		RecordingTelegram telegram = new RecordingTelegram(false);

		AlertDeliveryService.Result result =
				delivery(telegram, MINE).notifyOperational("MONITOR DOWN — cycles are failing");

		assertThat(result.sent()).isEqualTo(1);
		assertThat(telegram.sent).singleElement().asString().contains("MONITOR DOWN");
	}

	@Test
	@DisplayName("an operational notice obeys the destination check like any other alert")
	void operationalNoticeRefusesOtherDestinations() {
		// Telegram is configured here, so the authorisation layer is the only thing that can
		// refuse — a health notice is still account-adjacent and must not be the one message that
		// reaches an unauthorised chat.
		RecordingTelegram telegram = new RecordingTelegram(false);

		AlertDeliveryService.Result result =
				delivery(telegram, "999999999").notifyOperational("MONITOR DOWN");

		assertThat(result.sent()).isZero();
		assertThat(telegram.sent).isEmpty();
	}

	@Test
	@DisplayName("an empty operational notice sends nothing")
	void emptyOperationalNoticeIsNotSent() {
		RecordingTelegram telegram = new RecordingTelegram(false);

		assertThat(delivery(telegram, MINE).notifyOperational("  ").sent()).isZero();
		assertThat(delivery(telegram, MINE).notifyOperational(null).sent()).isZero();
		assertThat(telegram.sent).isEmpty();
	}

	@Test
	@DisplayName("a failure to report a failure is contained, never thrown")
	void operationalNoticeFailureIsContained() {
		// This runs inside the scheduled cycle's catch block. Throwing here would replace the
		// error being reported with a second one, and a scheduled task that throws is never
		// rescheduled — the alarm would end monitoring instead of announcing it.
		AlertDeliveryService delivery = delivery(new RecordingTelegram(true), MINE);

		AlertDeliveryService.Result result = delivery.notifyOperational("MONITOR DOWN");

		assertThat(result.failed()).isEqualTo(1);
		assertThat(result.sent()).isZero();
	}

	@Test
	@DisplayName("an alert Telegram did not take is sent once it answers again, marked delayed")
	void anOwedAlertIsSentLater() {
		RecordingTelegram telegram = new RecordingTelegram(true);
		AlertDeliveryService delivery = delivery(telegram, MINE);
		delivery.deliver(announce(verdict()));
		delivery.flushOwed();

		telegram.failing = false;
		delivery.flushOwed();
		delivery.flushOwed();

		assertThat(telegram.sent).singleElement().asString()
				.contains(AlertDeliveryService.DELAYED).contains("Apple");
	}

	@Test
	@DisplayName("redacted delivery carries no amount and no share count")
	void deliversRedacted() {
		RecordingTelegram telegram = new RecordingTelegram(false);
		delivery(telegram, MINE).deliver(announce(verdict()));

		assertThat(telegram.sent).singleElement().satisfies(entry -> {
			assertThat(entry).contains("SELL").contains("Apple").contains("+12.8%");
			assertThat(entry).doesNotContain("398.52").doesNotContain("shares");
		});
	}

	@Test
	@DisplayName("a send failure is contained and counted, never thrown")
	void sendFailureIsContained() {
		// The alert state is already committed by this point; failing the cycle here would
		// achieve nothing except making the next run look overdue.
		RecordingTelegram telegram = new RecordingTelegram(true);
		AlertDeliveryService delivery = delivery(telegram, MINE);

		assertThatCode(() -> delivery.deliver(announce(verdict()))).doesNotThrowAnyException();
		assertThat(delivery.deliver(announce(verdict())).failed()).isEqualTo(1);
	}

	@Test
	@DisplayName("one failure does not stop the rest being delivered")
	void oneFailureDoesNotStopTheBatch() {
		RecordingTelegram telegram = new RecordingTelegram(false);

		AlertDeliveryService.Result result =
				delivery(telegram, MINE).deliver(announce(verdict(), verdict(), verdict()));

		assertThat(result.sent()).isEqualTo(3);
		assertThat(result.isComplete()).isTrue();
	}

	@Test
	@DisplayName("alerts go out as HTML, so the markup renders instead of showing")
	void alertsAreSentAsHtml() {
		// The bug this pins: every alert body is built with <b> tags, and they were sent under no
		// parse mode at all — so the tags arrived as literal text on the phone.
		RecordingTelegram telegram = new RecordingTelegram(false);

		delivery(telegram, MINE).deliver(announce(verdict()));

		assertThat(telegram.sent).singleElement().asString().contains("<b>");
		assertThat(telegram.parseModes).containsExactly("HTML");
	}

	@Test
	@DisplayName("an earnings card is sent as HTML too")
	void earningsIsSentAsHtml() {
		RecordingTelegram telegram = new RecordingTelegram(false);

		delivery(telegram, MINE).deliverEarnings(List.of(
				new EarningsHit("US1", "Apple Inc", "AAPL",
						"tomorrow", false, false, new BigDecimal("1.0"), null, null, 1, null,
						null, null, null, true)));

		assertThat(telegram.parseModes).containsExactly("HTML");
	}

	@Test
	@DisplayName("an operational notice stays plain — its text is not built as markup")
	void operationalStaysPlain() {
		// Sending it as HTML would let a "<" in an error message cost the whole notice, and the
		// one message that reports a failure is the worst one to lose.
		RecordingTelegram telegram = new RecordingTelegram(false);

		delivery(telegram, MINE).notifyOperational("state store unavailable: a < b");

		assertThat(telegram.parseModes).containsExactly("");
	}

	@Test
	@DisplayName("an operational notice that carries HTML is sent under the parse mode")
	void operationalHtmlKeepsItsMarkup() {
		// The close notice's heading is the only operational text built as markup, and under the
		// bare sendMessage its tags reach the phone as literal angle brackets. Nothing else pins
		// this: the pushed-message inventory records the text and discards the mode.
		RecordingTelegram telegram = new RecordingTelegram(false);

		delivery(telegram, MINE).notifyOperationalHtml("<b>💰 Market close</b>\n📈 +€1.00");

		assertThat(telegram.parseModes).containsExactly("HTML");
	}

	@Test
	@DisplayName("a sample is marked, so it cannot be read as a live alert")
	void sampleIsMarked() {
		// The card carries a real verdict but synthetic history. Unmarked, it would be
		// indistinguishable on a phone from a holding that actually crossed its line.
		RecordingTelegram telegram = new RecordingTelegram(false);

		AlertDeliveryService.Result result = delivery(telegram, MINE)
				.deliverSample(verdict(), new BigDecimal("7.5"), true, false);

		assertThat(result.sent()).isEqualTo(1);
		assertThat(telegram.sent).singleElement().asString()
				.contains("|🧪 TEST alert\n")   // always the first line, so a preview shows it
				.contains("🔺")            // the new-high marker
				.contains("← +7.5%")       // the reading when it last alerted
				.contains("↑5.3");         // and how far it has come since, in points
		assertThat(telegram.parseModes).containsExactly("HTML");
	}

	@Test
	@DisplayName("a sample with no history supplied carries neither line")
	void sampleWithoutHistory() {
		RecordingTelegram telegram = new RecordingTelegram(false);

		delivery(telegram, MINE).deliverSample(verdict(), null, false, false);

		assertThat(telegram.sent).singleElement().asString()
				.startsWith(MINE + "|🧪 TEST alert\n")
				.doesNotContain("←").doesNotContain("🔺");
	}

	@Test
	@DisplayName("nothing to say sends nothing")
	void emptyIsQuiet() {
		RecordingTelegram telegram = new RecordingTelegram(false);

		assertThat(delivery(telegram, MINE).deliver(announce()).sent()).isZero();
		assertThat(telegram.sent).isEmpty();
	}

	@Test
	@DisplayName("a fixture run never reaches Telegram, whatever is configured")
	void fixtureRunStaysHermetic() {
		// Without this, a dev fixture run with the real secrets file present pushes fixture SELLs
		// to the real phone: fixture mode redirects state, and delivery needs redirecting too.
		RecordingTelegram telegram = new RecordingTelegram(false);
		AlertDeliveryService offline = new AlertDeliveryService(telegram, new ChatAuthorisationService(MINE),
				new AlertTextService(), MINE, "EUR", silentNotifier(), true);

		offline.deliver(announce(verdict()));
		offline.deliverSample(verdict(), null, false, false);
		offline.notifyOperational("MONITOR DOWN");

		assertThat(telegram.sent)
				.as("a token and an authorised chat must not be enough in fixture mode")
				.isEmpty();
	}

	@Nested
	@DisplayName("per-channel kinds")
	class Routing {

		/** UNKNOWN platform so nothing real pops; records what would have bannered. */
		final class RecordingNotifier extends DesktopNotifierService {

			private final List<String> banners = new ArrayList<>();

			RecordingNotifier() {
				super(Platform.UNKNOWN, Duration.ofSeconds(1));
			}

			@Override
			public boolean notify(String title, String body, String group) {
				this.banners.add(title);
				return true;
			}
		}

		private AlertDeliveryService routed(RecordingTelegram telegram, RecordingNotifier desktop,
				Set<AlertKind> desktopKinds, Set<AlertKind> telegramKinds) {
			return new AlertDeliveryService(telegram, new ChatAuthorisationService(MINE), new AlertTextService(),
					MINE, "EUR", desktop, false,
					new AlertDeliveryService.Routing(desktopKinds, telegramKinds));
		}

		@Test
		@DisplayName("a reminder Telegram still owes is on the desktop once, and stays owed")
		void owedReminderBannersOnce() {
			RecordingNotifier desktop = new RecordingNotifier();
			AlertDeliveryService delivery = routed(new RecordingTelegram(true), desktop,
					Set.of(AlertKind.REMINDER), Set.of(AlertKind.REMINDER));
			String title = "Apple reports tomorrow";

			assertThat(delivery.deliverReminder("text", new LocalAlertTextService.Banner(title, "b")))
					.isEqualTo(AlertDeliveryService.Delivery.FAILED);
			assertThat(delivery.deliverReminder("text", new LocalAlertTextService.Banner(title, "Late. b")))
					.isEqualTo(AlertDeliveryService.Delivery.FAILED);
			assertThat(desktop.banners).hasSize(1);
		}

		@Test
		@DisplayName("a kind not named for the desktop does not banner, and still reaches Telegram")
		void desktopFiltersIndependently() {
			RecordingTelegram telegram = new RecordingTelegram(false);
			RecordingNotifier desktop = new RecordingNotifier();

			routed(telegram, desktop, Set.of(AlertKind.BUY),
					Set.of(AlertKind.SELL, AlertKind.BUY)).deliver(announce(verdict()));

			assertThat(desktop.banners).as("a SELL must not banner on a BUY-only desktop").isEmpty();
			assertThat(telegram.sent).hasSize(1);
		}

		@Test
		@DisplayName("a kind not named for Telegram is not sent, and still banners")
		void telegramFiltersIndependently() {
			RecordingTelegram telegram = new RecordingTelegram(false);
			RecordingNotifier desktop = new RecordingNotifier();

			AlertDeliveryService.Result result = routed(telegram, desktop,
					Set.of(AlertKind.SELL, AlertKind.BUY), Set.of(AlertKind.BUY))
					.deliver(announce(verdict()));

			assertThat(telegram.sent).isEmpty();
			assertThat(result.sent()).isZero();
			assertThat(desktop.banners).hasSize(1);
		}

		@Test
		@DisplayName("watch moves obey WATCH on each channel")
		void watchMovesAreRouted() {
			RecordingTelegram telegram = new RecordingTelegram(false);
			RecordingNotifier desktop = new RecordingNotifier();
			var move = new WatchBandService.Move("US1", "Apple", "AAPL",
					new BigDecimal("110"), new BigDecimal("100"), new BigDecimal("10"),
					new BigDecimal("5"), "EUR");

			routed(telegram, desktop, Set.of(AlertKind.BUY), Set.of(AlertKind.WATCH))
					.deliverMoves(List.of(move));

			assertThat(desktop.banners).isEmpty();
			assertThat(telegram.sent).hasSize(1);
		}

		@Test
		@DisplayName("earnings cards and the no-earnings line obey EARNINGS")
		void earningsAreRouted() {
			RecordingTelegram telegram = new RecordingTelegram(false);
			RecordingNotifier desktop = new RecordingNotifier();
			AlertDeliveryService delivery = routed(telegram, desktop,
					Set.of(AlertKind.EARNINGS), Set.of(AlertKind.SELL));

			delivery.deliverEarnings(List.of(
					new EarningsHit("US1", "Apple Inc", "AAPL",
							"tomorrow", false, false, new BigDecimal("1.0"), null, null, 1, null,
							null, null, null, true)));
			delivery.deliverNoEarnings("today", 3, 0);

			assertThat(desktop.banners).as("EARNINGS is named for the desktop").hasSize(1);
			assertThat(telegram.sent).as("EARNINGS is not named for Telegram").isEmpty();
		}

		@Test
		@DisplayName("on-request messages bypass the kind filter; a desktop with no kinds is off")
		void onRequestBypassesRouting() {
			RecordingTelegram telegram = new RecordingTelegram(false);
			RecordingNotifier desktop = new RecordingNotifier();

			AlertDeliveryService.Result result = routed(telegram, desktop, Set.of(AlertKind.WATCH), Set.of())
					.deliverSample(verdict(), null, false, false);

			assertThat(result.sent()).as("a sample was asked for; empty kinds must not mute it")
					.isEqualTo(1);
			assertThat(desktop.banners).as("a SELL sample on a desktop routed only WATCH").hasSize(1);
		}

		@Test
		@DisplayName("a desktop with no kinds raises no banner, a sample included: its kinds are its switch")
		void emptyDesktopIsOff() {
			RecordingNotifier desktop = new RecordingNotifier();

			routed(new RecordingTelegram(false), desktop, Set.of(), Set.of()).deliverSample(verdict(), null, false,
					false);

			assertThat(desktop.banners).isEmpty();
		}
	}

	@Nested
	@DisplayName("the browser channel")
	class Browser {

		/** Records what would have been pushed, and pushes nothing. */
		final class RecordingBrowser extends BrowserPushService {

			private final List<String> pushed = new ArrayList<>();

			RecordingBrowser() {
				super(null, null, "", Clock.systemUTC());
			}

			@Override
			public boolean isConfigured() {
				return true;
			}

			private boolean subscribed = true;

			private int reached = 1;

			@Override
			public boolean isTaken(AlertKind kind) {
				return this.subscribed;
			}

			@Override
			public CompletableFuture<Integer> notify(AlertKind kind, String title, String body, String tag, String isin) {
				this.pushed.add(title + "|" + body);
				return CompletableFuture.completedFuture(this.reached);
			}
		}

		private AlertDeliveryService routed(RecordingBrowser browser, boolean offline,
				Set<AlertKind> browserKinds) {
			AlertDeliveryService delivery = new AlertDeliveryService(new RecordingTelegram(false),
					new ChatAuthorisationService(MINE), new AlertTextService(), MINE, "EUR",
					silentNotifier(), offline,
					new AlertDeliveryService.Routing(Set.of(), Set.of(AlertKind.SELL), browserKinds));
			delivery.pushToBrowsers(browser);
			return delivery;
		}

		@Test
		@DisplayName("a routed kind reaches the browsers naming the kind, the holding and the price")
		void routedKindIsPushed() {
			RecordingBrowser browser = new RecordingBrowser();

			routed(browser, false, Set.of(AlertKind.SELL)).deliver(announce(verdict()));

			assertThat(browser.pushed).singleElement().satisfies(text -> assertThat(text)
					.contains("SELL").contains("Apple (AAPL)").contains("|Now ")
					.doesNotContain(" shares"));
		}

		@Test
		@DisplayName("a kind not named for the browser is not pushed")
		void unroutedKindIsNot() {
			RecordingBrowser browser = new RecordingBrowser();

			routed(browser, false, Set.of(AlertKind.BUY)).deliver(announce(verdict()));

			assertThat(browser.pushed).isEmpty();
		}

		@Test
		@DisplayName("a fixture run pushes nothing: a fixture SELL on a phone reads as a live one")
		void offlinePushesNothing() {
			RecordingBrowser browser = new RecordingBrowser();
			AlertDeliveryService delivery = routed(browser, true, Set.of(AlertKind.values()));

			delivery.deliver(announce(verdict()));
			delivery.deliverSample(verdict(), null, false, false);

			assertThat(browser.pushed).isEmpty();
		}

		@Test
		@DisplayName("a reminder pushed to a browser counts as delivered with Telegram unrouted")
		void reminderToBrowserIsDelivered() {
			RecordingBrowser browser = new RecordingBrowser();

			AlertDeliveryService.Delivery outcome = routed(browser, false, Set.of(AlertKind.REMINDER))
					.deliverReminder("text", new LocalAlertTextService.Banner("Apple reports tomorrow", "b"));

			assertThat(outcome).isEqualTo(AlertDeliveryService.Delivery.SENT);
			assertThat(browser.pushed).containsExactly("Apple reports tomorrow|b");
		}

		@Test
		@DisplayName("a push no push service took leaves the reminder owed")
		void unreachedPushIsAFailure() {
			RecordingBrowser browser = new RecordingBrowser();
			browser.reached = 0;

			assertThat(routed(browser, false, Set.of(AlertKind.REMINDER))
					.deliverReminder("text", new LocalAlertTextService.Banner("Apple reports tomorrow", "b")))
					.isEqualTo(AlertDeliveryService.Delivery.FAILED);
		}

		@Test
		@DisplayName("a reminder no browser would show is not called delivered")
		void reminderWithoutABrowserIsSuppressed() {
			RecordingBrowser browser = new RecordingBrowser();
			browser.subscribed = false;

			assertThat(routed(browser, false, Set.of(AlertKind.REMINDER))
					.deliverReminder("text", new LocalAlertTextService.Banner("Apple reports tomorrow", "b")))
					.isEqualTo(AlertDeliveryService.Delivery.SUPPRESSED);
		}
	}
}
