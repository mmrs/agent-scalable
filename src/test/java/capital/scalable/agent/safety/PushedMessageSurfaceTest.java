package capital.scalable.agent.safety;

import capital.scalable.agent.console.service.ChatProviderRequestService;
import capital.scalable.agent.schedule.model.EarningsHit;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.time.Clock;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.AlertKind;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;
import capital.scalable.agent.console.service.ConsoleSignInService;
import capital.scalable.agent.console.service.RestartRequestService;
import capital.scalable.agent.console.service.SettingChangeService;
import capital.scalable.agent.schedule.service.SessionExpiryService;
import capital.scalable.agent.chat.service.ChatSignInService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.entity.SessionSightingEntity;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.chat.service.AlertTextService;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.service.ChatAuthorisationService;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;
import capital.scalable.agent.platform.service.DesktopNotifierService;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.push.service.BrowserPushService;
import capital.scalable.agent.schedule.model.Announcement;
import capital.scalable.agent.schedule.model.EarningsReaction;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.reports.model.Granularity;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.schedule.service.BackgroundStatusService;
import capital.scalable.agent.schedule.service.DailyPnlNoticeService;
import capital.scalable.agent.schedule.service.PowerHealthService;
import capital.scalable.agent.schedule.service.ShutdownNoticeService;
import capital.scalable.agent.schedule.service.StartupNoticeService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;

/**
 * The second inventory: what the agent says when nobody asked.
 *
 * <p>{@code FeatureSurfaceTest} enumerates capabilities the user invokes, and every entry there is
 * a tool with a name.
 *
 * <p>Pushed messages have no tool to assert on, so they were absent from it entirely — the word
 * "alert" did not appear — and that absence is why every difference between the two systems'
 * alerts was found by reading code rather than by the test whose job it was.
 *
 * <p>A message that arrives unbidden deserves more scrutiny than one that was asked for, not less:
 * it reaches a lock screen, it is the only part of the agent that acts without an audience, and it
 * is the part a user cannot inspect before it happens.
 *
 * <p>Each entry is checked by sending it, not by reflecting on it: a method that exists but
 * delivers nothing is exactly the failure this is meant to catch.
 */
class PushedMessageSurfaceTest {

	/** A Telegram client that records instead of sending. */
	private static final class Recording extends TelegramClient {

		private final List<String> sent = new ArrayList<>();

		private Recording() {
			// The public constructor is safe here precisely because every method this test calls
			// is overridden below: nothing in this class can reach the network.
			super("test-token", Duration.ofSeconds(1));
		}

		@Override
		public boolean isConfigured() {
			return true;
		}

		// send() rather than sendMessage(): the real sendMessage delegates to it, so overriding
		// the delegate records both callers. Stubbing only sendMessage left every alert's parse
		// mode unobserved, which is how they all shipped with their HTML tags showing.
		@Override
		public List<Long> send(String chatId, String text, String parseMode) {
			this.sent.add(text);
			return List.of(1L);
		}
	}

	private static final String CHAT = "4242";

	/** Each pushed message, named, with the call that produces it. */
	private static final Map<String, Function<AlertDeliveryService, AlertDeliveryService.Result>> PUSHED =
			new LinkedHashMap<>(Map.of(
					"verdict alert — a holding crossed its sell or buy line",
					delivery -> delivery.deliver(List.of(Announcement.of(verdict()))),

					"watchlist alert — a watched name moved past its band",
					delivery -> delivery.deliverMoves(List.of(move())),

					"operational notice — the agent reporting on itself",
					delivery -> delivery.notifyOperational("monitoring resumed after a gap"),

					// Same channel as the notice above, listed separately because it is a different
					// message with a different trigger: this one fires on deployment, which is the
					// one moment nobody is watching the chat for an alert.
					"deployment notice — what came up, and what did not",
					delivery -> delivery.notifyOperationalHtml(StartupNoticeService.compose(
							List.of(new BackgroundStatusService.Component(
									"monitor", true, true, "runs on the configured interval")),
							SessionMode.UNKNOWN)),

					// The host's own power, not the portfolio's. Listed because it is pushed: it
					// arrives unbidden on a lock screen like every other entry here.
					"power warning — the machine has been on battery",
					delivery -> delivery.notifyOperational(powerWatch().observe(
							new PowerReading(PowerSource.BATTERY, 78),
							Instant.parse("2026-09-10T08:05:00Z")).orElse("")),

					// Its pair, and a separate trigger: this one fires on recovery, and only when
					// the warning above actually went out.
					"power all-clear — the machine is back on AC",
					delivery -> delivery.notifyOperational(warnedWatch().observe(
							new PowerReading(PowerSource.MAINS, 79),
							Instant.parse("2026-09-10T08:08:00Z")).orElse("")),

					// The deploy notice's counterpart, and the reason silence after an ON BATTERY
					// warning is no longer ambiguous.
					"shutdown notice — the agent is going down",
					delivery -> delivery.notifyOperational(ShutdownNoticeService.compose(
							Duration.ofHours(7), new PowerReading(PowerSource.BATTERY, 62))),

					// The one entry here that may carry a euro figure, by the user's own ask on
					// 22.09.2026: it exists to say what the day made.
					//
					// agent.pnl-notice.amounts is the switch, and false gives it the redaction
					// every other message in this inventory has unconditionally.
					"market-close notice — what the day realized",
					delivery -> delivery.notifyOperationalHtml(DailyPnlNoticeService.compose(
							closedDay(), true, true, List.of(),
							Granularity.MONTH).orElse("")),

					// The digest's first slot, ahead of its cards: percentages after a report,
					// never an amount, since an earnings window knows no position size.
					"earnings reaction block — windows closed at the last session",
					delivery -> delivery.deliverEarningsReactions(List.of(new EarningsReaction(
							"Apple Inc", "AAPL", true, LocalDate.of(2026, 9, 21), 1,
							new BigDecimal("3.2"), null)))));

	private static final Instant SIGNED_IN = Instant.parse("2026-10-10T10:05:00Z");

	static {
		// The session's end, which only the user can act on (rule 2). Both invite /login and
		// neither signs in. Added here rather than in Map.of above, which holds at most ten.
		PUSHED.put("session reminder — the broker session ends within a day",
				delivery -> delivery.notifyOperationalHtml(sessionExpiry().observe("fp",
						new SessionSightingEntity("fp", SIGNED_IN, null),
						SIGNED_IN.plus(Duration.ofDays(6))).message()));
		PUSHED.put("session ended — the broker session has lapsed",
				delivery -> {
					SessionExpiryService expiry = sessionExpiry();
					expiry.observe("fp", new SessionSightingEntity("fp", SIGNED_IN, null),
							SIGNED_IN);
					return delivery.notifyOperationalHtml(
							expiry.observe("", null, SIGNED_IN.plus(Duration.ofDays(7))).message());
				});
		// Once per sign-in found not read-only, as a terminal one without the flag is; invites /login
		// and signs in to nothing itself.
		PUSHED.put("session not read-only — a sign-in can trade through the CLI",
				delivery -> delivery.notifyOperationalHtml(SessionExpiryService.notReadOnlyMessage()));
		PUSHED.put("earnings digest — who reports today",
				delivery -> delivery.deliverEarnings(List.of(new EarningsHit("US1", "Apple Inc", "AAPL", "today",
						false, false, new BigDecimal("3.2"), null, null, 1, null, null, null, null, true))));
		// Sent in place of the cards, on a day whose reports all moved too little to card.
		PUSHED.put("small movers' notice — names report, none moved enough to card",
				delivery -> delivery.deliverNoEarnings("today", 90, 2));
		// Follows a /login the user sent, but arrives minutes later and unannounced, when the
		// browser sign-in finishes.
		PUSHED.put("sign-in outcome — READ-ONLY confirmed after /login",
				delivery -> delivery.notifyOperationalHtml(signInOutcome()));
		// Out of band to the owner alone, since the sign-in page answers a spent hour like any other.
		PUSHED.put("console sign-in — the hour's codes are spent",
				delivery -> delivery.notifyOperational(LoginCodeDeliveryService.spentText()));
		// Asked for on the console's sign-in page, but it arrives in the chat on its own. The
		// application's own path sends it, never the chat model.
		PUSHED.put("console sign-in code — the Telegram fallback for the console",
				delivery -> delivery.notifyOperational(LoginCodeDeliveryService.telegramText("482913",
						Duration.ofMinutes(5))));
		// The settings page's second factor, sent by the application when a change is saved.
		PUSHED.put("console settings code — confirms one change from the console",
				delivery -> delivery.notifyOperational(SettingChangeService.telegramText(
						"agent.watch.enabled", "true", "482913", Duration.ofMinutes(5))));
		// The restart button's second factor, sent by the application when a restart is asked for.
		// The Session page's second factor, sent by the application before a sign-in starts.
		PUSHED.put("console sign-in code — confirms one read-only broker sign-in from the console",
				delivery -> delivery.notifyOperational(ConsoleSignInService.telegramText("482913",
						Duration.ofMinutes(5))));
		PUSHED.put("console chat provider code — confirms one switch of who answers here",
				delivery -> delivery.notifyOperational(ChatProviderRequestService.telegramText("claude", "482913",
						Duration.ofMinutes(5))));
		PUSHED.put("console restart code — confirms one restart from the console",
				delivery -> delivery.notifyOperational(RestartRequestService.telegramText("482913",
						Duration.ofMinutes(5))));
	}

	private static SessionExpiryService sessionExpiry() {
		return new SessionExpiryService(Duration.ofDays(7), Duration.ofHours(24),
				ZoneId.of("Europe/Berlin"));
	}

	private static String signInOutcome() {
		SessionModeDetectorService modes = mock(SessionModeDetectorService.class);
		when(modes.detect(any())).thenReturn(
				new SessionModeDetectorService.Status(SessionMode.READ_ONLY, "someone", "test"));
		return new ChatSignInService(
				ScClient.offline(new CommandGuard(List.of("login"), List.of("whoami"), true),
						Path.of("tests", "fixtures").toAbsolutePath().normalize()),
				modes, mock(AlertDeliveryService.class), sessionExpiry(),
				Clock.fixed(SIGNED_IN, ZoneOffset.UTC), Duration.ofMinutes(15))
				.outcome(new ScClient.SignInEnd(false, 0));
	}

	/**
	 * Pushed messages the previous system sends and this one does not yet.
	 *
	 * <p>Listed rather than omitted: an unsent message is invisible by nature, so the only way it
	 * stays visible is to write it down next to the ones that work.
	 */
	private static final Map<String, String> OUTSTANDING = Map.of();

	/** A day with one sale in it, so the close notice has something to report. */
	private static PnlReport closedDay() {
		LocalDate day = LocalDate.of(2026, 9, 22);
		return PnlReport.from(day, LocalTime.of(23, 15), SessionMode.UNKNOWN, "MONITOR",
				new RealizedLedgerService.Report(List.of(new RealizedLedgerService.Sale(day,
						"US30303M1027", "Meta Platforms A", new BigDecimal("1"),
						new BigDecimal("615.30"), new BigDecimal("471.15"),
						new BigDecimal("24.50"))), List.of(), "EUR"), 0);
	}

	private static Verdict verdict() {
		return new Verdict("US0378331005", "Apple", "AAPL", Action.SELL, false,
				new BigDecimal("12"), new BigDecimal("292.40"), new BigDecimal("259.19"),
				new BigDecimal("3508.80"), new BigDecimal("398.52"), new BigDecimal("12.8"),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	/** A watch that has just crossed its window, so observe() yields the warning. */
	private static PowerHealthService powerWatch() {
		PowerHealthService health = new PowerHealthService(Duration.ofMinutes(5),
				Duration.ofMinutes(15));
		health.observe(new PowerReading(PowerSource.BATTERY, 78),
				Instant.parse("2026-09-10T08:00:00Z"));
		return health;
	}

	/** The same watch after the warning went out, so the next reading is the all-clear. */
	private static PowerHealthService warnedWatch() {
		PowerHealthService health = powerWatch();
		health.observe(new PowerReading(PowerSource.BATTERY, 78),
				Instant.parse("2026-09-10T08:05:00Z"));
		return health;
	}

	private static WatchBandService.Move move() {
		return new WatchBandService.Move("CA82509L1076", "Shopify", "SHOP", new BigDecimal("106.20"),
				new BigDecimal("100.00"), new BigDecimal("6.2"), new BigDecimal("5.0"), "USD");
	}

	/** UNKNOWN has no notifier command, so the desktop channel is inert in these tests. */
	private static DesktopNotifierService silentNotifier() {
		return new DesktopNotifierService(
				Platform.UNKNOWN,
				Duration.ofSeconds(1));
	}

	private static AlertDeliveryService deliveryTo(Recording telegram) {
		return new AlertDeliveryService(telegram, new ChatAuthorisationService(CHAT), new AlertTextService(),
				CHAT, "EUR", silentNotifier());
	}

	@Test
	@DisplayName("every pushed message named here actually reaches the chat")
	void everyPushedMessageIsSent() {
		List<String> silent = new ArrayList<>();
		PUSHED.forEach((name, send) -> {
			Recording telegram = new Recording();
			AlertDeliveryService.Result result = send.apply(deliveryTo(telegram));
			if (telegram.sent.isEmpty() || result.sent() == 0) {
				silent.add(name);
			}
		});

		assertThat(silent)
				.as("claimed as pushed but nothing was sent:%n  %s", String.join("%n  ", silent))
				.isEmpty();
	}

	@Test
	@DisplayName("no pushed message carries a holding's amount or share count")
	void nothingPushedCarriesAnAmount() {
		// The one property that must hold across every message in this inventory, checked here
		// rather than per-message so a new entry cannot be added without it applying.
		//
		// One exception, and only one: the market-close notice states the day's realized figure,
		// by the user's ask. agent.pnl-notice.amounts=false puts it back under the rule, which
		// theCloseNoticeCanBeRedacted pins.
		PUSHED.forEach((name, send) -> {
			Recording telegram = new Recording();
			send.apply(deliveryTo(telegram));
			assertThat(telegram.sent).as(name)
					.allSatisfy(text -> assertThat(text)
							.doesNotContain("398.52").doesNotContain(" shares"));
		});
	}

	@Test
	@DisplayName("the close notice's redaction actually redacts")
	void theCloseNoticeCanBeRedacted() {
		// The entry above is the one message here that may carry a euro figure. What has to hold
		// is that agent.pnl-notice.amounts=false puts it back under the rule the rest obey.
		Recording telegram = new Recording();

		deliveryTo(telegram).notifyOperationalHtml(DailyPnlNoticeService.compose(
				closedDay(), false, true, List.of(),
				Granularity.MONTH).orElse(""));

		assertThat(telegram.sent).hasSize(1);
		assertThat(telegram.sent.get(0)).as("no amount survives the redacted form")
				.doesNotContain("144.15").doesNotContain("24.50").doesNotContain("€")
				.contains("A profit day over 1 sale");
	}

	@Test
	@DisplayName("an unauthorised chat receives none of them")
	void noneReachesAnUnauthorisedChat() {
		PUSHED.forEach((name, send) -> {
			Recording telegram = new Recording();
			AlertDeliveryService elsewhere = new AlertDeliveryService(telegram, new ChatAuthorisationService(CHAT),
					new AlertTextService(), "9999", "EUR", silentNotifier());

			send.apply(elsewhere);

			assertThat(telegram.sent).as("%s must not reach an unconfigured chat", name).isEmpty();
		});
	}

	@Test
	@DisplayName("the desktop banner carries what Telegram's does not, and that is the point")
	void theLocalChannelIsDeliberatelyDifferent() {
		// The asymmetry is the design, so it is asserted rather than left to be rediscovered.
		// Telegram crosses a third party and is redacted; the banner is drawn on the user's own
		// screen and withholds nothing.
		//
		// A later refactor that "unifies" the two texts would either leak amounts to a relay or hide
		// them from the person the alert is for — and both would pass every other test in this file.
		List<String> banners = new ArrayList<>();
		Recording telegram = new Recording();
		AlertDeliveryService delivery = new AlertDeliveryService(telegram, new ChatAuthorisationService(CHAT),
				new AlertTextService(), CHAT, "EUR",
				new DesktopNotifierService(
						Platform.UNKNOWN,
						Duration.ofSeconds(1)) {
					@Override
					public boolean notify(String title, String body, String group) {
						banners.add(title + "\n" + body);
						return true;
					}
				});

		delivery.deliver(List.of(Announcement.of(verdict())));

		assertThat(banners).as("the cycle must reach the local channel at all").hasSize(1);
		assertThat(banners.get(0)).as("the local banner keeps the full reading")
				.contains("398.52").contains("12 shares");
		assertThat(telegram.sent).as("the same event, redacted for the relay")
				.allSatisfy(text -> assertThat(text)
						.doesNotContain("398.52").doesNotContain(" shares"));
	}

	@Test
	@DisplayName("a browser notification carries prices and percentages, never a euro P/L, a position value or a share count")
	void theBrowserChannelCarriesNoAmounts() {
		// It is encrypted on the way, but it lands on whatever lock screen each subscribed browser
		// runs on — so it carries what Telegram does and less than the desktop.
		List<String> pushed = new ArrayList<>();
		AlertDeliveryService delivery = new AlertDeliveryService(new Recording(),
				new ChatAuthorisationService(CHAT), new AlertTextService(), CHAT, "EUR", silentNotifier(),
				false, AlertDeliveryService.Routing.all());
		delivery.pushToBrowsers(new BrowserPushService(null, null, "", Clock.systemUTC()) {
			@Override
			public boolean isConfigured() {
				return true;
			}

			@Override
			public CompletableFuture<Integer> notify(AlertKind kind, String title, String body, String tag, String isin) {
				pushed.add(title + "\n" + body);
				return CompletableFuture.completedFuture(1);
			}
		});

		delivery.deliver(List.of(Announcement.of(verdict())));
		delivery.deliverMoves(List.of(move()));
		delivery.deliverSample(verdict(), null, false, false);

		assertThat(pushed).as("the cycle and a sample must reach the browser channel at all").hasSize(3);
		assertThat(pushed).allSatisfy(text -> assertThat(text)
				.doesNotContain("398.52").doesNotContain("3,508.80").doesNotContain("3508.80")
				.doesNotContain(" shares").doesNotContain(" share,"));
		assertThat(pushed.get(0)).as("the price is what the user asked to see")
				.contains("292.40").contains("259.19");
	}

	@Test
	@DisplayName("the desktop banner is raised even when no chat is configured")
	void theLocalChannelDoesNotDependOnTelegram() {
		// The regression this pins: gating the banner on the Telegram destination meant a machine
		// with no bot token alerted nowhere at all, while every status surface reported it working.
		List<String> banners = new ArrayList<>();
		AlertDeliveryService delivery = new AlertDeliveryService(new Recording(), new ChatAuthorisationService(""),
				new AlertTextService(), "", "EUR",
				new DesktopNotifierService(
						Platform.UNKNOWN,
						Duration.ofSeconds(1)) {
					@Override
					public boolean notify(String title, String body, String group) {
						banners.add(title);
						return true;
					}
				});

		delivery.deliver(List.of(Announcement.of(verdict())));
		delivery.deliverMoves(List.of(move()));

		assertThat(banners).hasSize(2);
	}

	@Test
	@DisplayName("the outstanding list is honest, and does not describe something already sent")
	void outstandingIsHonest() {
		OUTSTANDING.forEach((message, why) -> {
			System.out.println("[pushed] outstanding: " + message + " — " + why);
			assertThat(why).as("%s must say why", message).isNotBlank();
			assertThat(PUSHED.keySet())
					.as("%s is listed as outstanding but also as delivered", message)
					.noneMatch(delivered -> delivered.startsWith(message.split(" — ")[0]));
		});
	}
}
