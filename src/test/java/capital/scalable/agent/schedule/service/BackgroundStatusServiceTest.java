package capital.scalable.agent.schedule.service;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.service.ChatBridgeStatusService;
import capital.scalable.agent.chat.service.PollerSupervisorService;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.config.PowerProperties;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.platform.service.PowerSourceService;
import capital.scalable.agent.reminders.repository.ReminderRepository;
import capital.scalable.agent.schedule.service.BackgroundStatusService.Component;
import capital.scalable.agent.schedule.service.EarningsScheduleService;

import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What the status reading is allowed to claim.
 *
 * <p>Every case here is one where the previous version said something it could not know: a chat
 * bridge reported on whether a bean existed, a poller called healthy before it had run, and a key
 * string reported as though a request had succeeded.
 */
@DisplayName("background status")
class BackgroundStatusServiceTest {

	/** An ObjectProvider over one value, or none. */
	@SuppressWarnings("unchecked")
	/** No reminders recorded — these cases are about the other components. */
	private static ReminderRepository noReminders() {
		ReminderRepository empty = mock(ReminderRepository.class);
		when(empty.pending()).thenReturn(List.of());
		return empty;
	}

	private static <T> ObjectProvider<T> provider(T value) {
		ObjectProvider<T> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(value);
		return provider;
	}

	private static TelegramClient telegram(boolean configured) {
		TelegramClient client = mock(TelegramClient.class);
		when(client.isConfigured()).thenReturn(configured);
		return client;
	}

	private static ChatBridgeStatusService poller(boolean usable, String reason) {
		ChatBridgeStatusService poller = mock(ChatBridgeStatusService.class);
		when(poller.isUsable()).thenReturn(usable);
		when(poller.unusableReason()).thenReturn(reason);
		return poller;
	}

	private static BackgroundStatusService service(Path reports, ChatBridgeStatusService chat,
			PollerSupervisorService supervisor, boolean hasKey) {
		return service(reports, chat, supervisor, hasKey, null);
	}

	/**
	 * @param earnings presence is all that is read — the schedule bean exists or it does not — so a
	 *     bare instance stands in for "scheduled" without building its five collaborators
	 */
	private static BackgroundStatusService service(Path reports, ChatBridgeStatusService chat,
			PollerSupervisorService supervisor, boolean hasKey, EarningsScheduleService earnings) {
		return service(reports, chat, supervisor, hasKey, earnings,
				mock(EarningsCalendarRepository.class));
	}

	private static BackgroundStatusService service(Path reports, ChatBridgeStatusService chat,
			PollerSupervisorService supervisor, boolean hasKey, EarningsScheduleService earnings,
			EarningsCalendarRepository calendar) {
		return new BackgroundStatusService(provider(supervisor), provider(chat), telegram(true),
				new FinanceClient(hasKey ? "key" : "", Duration.ofSeconds(1), Duration.ZERO),
				provider(earnings), true, cachingTrades(), calendar, () -> Duration.ofHours(1),
				provider(null), provider(null), noReminders(),
				provider(null), blindPower());
	}

	/** UNKNOWN has no power interface, so the reading is blind unless a test wants otherwise. */
	private static PowerSourceService blindPower() {
		return new PowerSourceService(Platform.UNKNOWN, new PowerProperties(
				Duration.ofSeconds(15), Duration.ofMinutes(5), Duration.ofSeconds(5),
				Duration.ofMinutes(15)));
	}

	private static EarningsScheduleService scheduled() {
		// Presence is all that is read — the schedule bean exists or it does not.
		return mock(EarningsScheduleService.class);
	}

	/**
	 * A normaliser with caching switched on — what every test not about trade-history wants.
	 * The repository is a bare mock: caching() asks only whether one was wired, never calls it.
	 */
	private static TradeNormaliserService cachingTrades() {
		TradeNormaliserService trades = new TradeNormaliserService();
		trades.cacheHistoryWith(mock(TradeHistoryRepository.class),
				Duration.ofDays(60), Duration.ofHours(12), Duration.ofDays(1), Clock.systemUTC());
		return trades;
	}

	private static Component named(List<Component> components, String name) {
		return components.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
	}

	@Test
	@DisplayName("chat that cannot run reports why, and is not called enabled")
	void chatOffReportsTheReason(@TempDir Path reports) {
		// The bug this pins: enabled came from bean presence, and the supervisor bean exists even
		// when the bridge is off, so chat read as enabled on a machine with no token at all.
		List<Component> components = service(reports,
				poller(false, "agent.chat.enabled is false"),
				new PollerSupervisorService(Duration.ofSeconds(1), Duration.ofSeconds(2)), true)
				.components();

		Component chat = named(components, "chat");
		assertThat(chat.enabled()).isFalse();
		assertThat(chat.isOperational()).isFalse();
		assertThat(chat.detail()).isEqualTo("agent.chat.enabled is false");
	}

	@Test
	@DisplayName("a poller that has run nothing yet is running, not healthy")
	void freshPollerIsNotClaimedHealthy(@TempDir Path reports) {
		List<Component> components = service(reports, poller(true, ""),
				new PollerSupervisorService(Duration.ofSeconds(1), Duration.ofSeconds(2)), true)
				.components();

		assertThat(named(components, "chat").detail())
				.isEqualTo("running; no poll cycle has completed yet");
	}

	@Test
	@DisplayName("every provider's readiness is named, so an unavailable one is known before it is asked")
	void providerReadinessIsNamed(@TempDir Path reports) {
		ChatBridgeStatusService poller = poller(true, "");
		when(poller.providerStatus()).thenReturn(new java.util.LinkedHashMap<>(Map.of(
				"antigravity", "no sign-in file", "claude", "")));

		List<Component> components = service(reports, poller,
				new PollerSupervisorService(Duration.ofSeconds(1), Duration.ofSeconds(2)), true)
				.components();

		assertThat(named(components, "chat").detail())
				.startsWith("running; no poll cycle has completed yet; providers: ")
				.contains("antigravity unavailable — no sign-in file")
				.contains("claude ready");
	}

	@Test
	@DisplayName("a poll cycle that ran is reported as evidence")
	void acycleThatRanIsCounted(@TempDir Path reports) throws Exception {
		PollerSupervisorService supervisor =
				new PollerSupervisorService(Duration.ofSeconds(1), Duration.ofSeconds(2));
		supervisor.runOnce(() -> {
		});

		List<Component> components =
				service(reports, poller(true, ""), supervisor, true).components();

		assertThat(named(components, "chat").detail()).isEqualTo("healthy after 1 cycle(s)");
	}

	@Test
	@DisplayName("a market-data key claims only that it is set")
	void keySetIsNotSuccess(@TempDir Path reports) {
		// isAvailable() is a non-blank string and nothing more: no request has been made, and the
		// key may still be rejected or rate-limited.
		assertThat(named(service(reports, poller(true, ""), null, true).components(), "market-data")
				.detail())
				.contains("a key is set")
				.doesNotContain("configured");
	}

	@Test
	@DisplayName("earnings scheduled without a market-data key is empty, and says so")
	void earningsWithoutAKey(@TempDir Path reports) {
		// Scheduled-and-blind sends "nothing today" every day, which reads exactly like a quiet week.
		Component earnings = named(service(reports, poller(true, ""), null, false, scheduled())
				.components(), "earnings");

		assertThat(earnings.detail()).contains("always empty");
		assertThat(earnings.isOperational()).as("scheduled but blind is not operational").isFalse();
	}

	@Test
	@DisplayName("earnings switched off is distinguished from earnings that cannot read")
	void earningsDisabledIsADifferentAnswer(@TempDir Path reports) {
		assertThat(named(service(reports, poller(true, ""), null, true).components(), "earnings")
				.detail()).contains("disabled by configuration");
	}

	@Test
	@DisplayName("trade-history syncing names its own interval")
	void tradeHistorySyncingReportsItsInterval(@TempDir Path reports) {
		Component tradeHistory = named(service(reports, poller(true, ""), null, true).components(),
				"trade-history");

		assertThat(tradeHistory.isOperational()).isTrue();
		assertThat(tradeHistory.detail()).isEqualTo("ticks every 1h to keep the trade cache warm");
	}

	@Test
	@DisplayName("trade-history caching off is a real mode, not a failure to hide")
	void tradeHistoryCachingOffIsNotAFailure(@TempDir Path reports) {
		// Never cacheHistoryWith(...): exactly what history-cache: 0 leaves the normaliser as.
		TradeNormaliserService uncached = new TradeNormaliserService();
		BackgroundStatusService service = new BackgroundStatusService(provider(null),
				provider(poller(true, "")), telegram(true),
				new FinanceClient("key", Duration.ofSeconds(1), Duration.ZERO), provider(null), true, uncached, mock(EarningsCalendarRepository.class), () -> Duration.ofHours(1),
				provider(null), provider(null), noReminders(),
				provider(null), blindPower());

		Component tradeHistory = named(service.components(), "trade-history");
		assertThat(tradeHistory.isOperational()).isFalse();
		assertThat(tradeHistory.detail()).contains("history-cache is 0");
	}

	@Test
	@DisplayName("the interval reads in the unit it was configured in, not raw ISO-8601")
	void intervalIsHumanised(@TempDir Path reports) {
		// "PT1H" is correct and unreadable; every value here started as a config string like "1h"
		// or "90m", so the detail a person reads should look like that, not like Duration#toString.
		assertThat(intervalDetail(reports, Duration.ofDays(2))).isEqualTo("2d");
		assertThat(intervalDetail(reports, Duration.ofHours(12))).isEqualTo("12h");
		assertThat(intervalDetail(reports, Duration.ofMinutes(5))).isEqualTo("5m");
		// Not a whole day, hour or minute: the fallback stays exact rather than rounding a real
		// interval into a wrong one.
		assertThat(intervalDetail(reports, Duration.ofMinutes(90))).isEqualTo("90m");
		assertThat(intervalDetail(reports, Duration.ofSeconds(30))).isEqualTo("30s");
	}

	private static String intervalDetail(Path reports, Duration interval) {
		BackgroundStatusService service = new BackgroundStatusService(provider(null),
				provider(poller(true, "")), telegram(true),
				new FinanceClient("key", Duration.ofSeconds(1), Duration.ZERO), provider(null), true, cachingTrades(), mock(EarningsCalendarRepository.class), () -> interval,
				provider(null), provider(null), noReminders(),
				provider(null), blindPower());

		String detail = named(service.components(), "trade-history").detail();
		return detail.substring("ticks every ".length(), detail.indexOf(" to keep"));
	}

	/**
	 * A reminder nobody can see is one the user cannot tell from a feature that quietly stopped.
	 *
	 * <p>Written because the ticker shipped without appearing here at all, and the only way that
	 * surfaced was the user reading the status and noticing the absence.
	 */
	private static BackgroundStatusService withReminders(Path reports,
			ReminderScheduleService schedule, int pending) {
		ReminderRepository repository = mock(ReminderRepository.class);
		when(repository.pending()).thenReturn(java.util.Collections.nCopies(pending, null));
		return new BackgroundStatusService(provider(null), provider(poller(true, "")),
				telegram(true), new FinanceClient("key", Duration.ofSeconds(1), Duration.ZERO),
				provider(null), true, cachingTrades(),
				mock(EarningsCalendarRepository.class), () -> Duration.ofHours(1),
				provider(null), provider(schedule), repository,
				provider(null), blindPower());
	}

	@Test
	@DisplayName("reminders are reported, with how many are still waiting")
	void remindersAreReported(@TempDir Path reports) {
		Component reminders = named(withReminders(reports,
				mock(ReminderScheduleService.class), 2).components(), "reminders");

		assertThat(reminders.isOperational()).isTrue();
		assertThat(reminders.detail())
				.as("the count is the half a reader can act on")
				.contains("2 waiting");
	}

	@Test
	@DisplayName("a switched-off reminder ticker says so rather than going missing")
	void aDisabledTickerIsStillReported(@TempDir Path reports) {
		Component reminders = named(withReminders(reports, null, 0).components(), "reminders");

		assertThat(reminders.enabled()).isFalse();
		assertThat(reminders.detail()).contains("disabled by configuration");
	}

	@Test
	@DisplayName("power is off by configuration when the watch is not wired")
	void powerOffWhenNotScheduled(@TempDir Path reports) {
		Component power = named(
				service(reports, poller(true, ""), null, true).components(), "power");

		assertThat(power.enabled()).isFalse();
		assertThat(power.configured()).as("nothing is broken; it is switched off").isTrue();
		assertThat(power.detail()).contains("disabled by configuration");
	}

	@Test
	@DisplayName("a watch that can see no power source is reported as unconfigured, not working")
	void powerBlindIsNotOperational(@TempDir Path reports) {
		// The failure this pins: a watch running on a host that publishes no power source would
		// otherwise report operational while being structurally unable to see a loss.
		BackgroundStatusService service = new BackgroundStatusService(provider(null),
				provider(poller(true, "")), telegram(true),
				new FinanceClient("key", Duration.ofSeconds(1), Duration.ZERO), provider(null), true, cachingTrades(), mock(EarningsCalendarRepository.class),
				() -> Duration.ofHours(1), provider(null), provider(null), noReminders(),
				provider(mock(PowerScheduleService.class)), blindPower());

		Component power = named(service.components(), "power");

		assertThat(power.enabled()).isTrue();
		assertThat(power.isOperational()).isFalse();
		assertThat(power.detail()).contains("publishes no power source");
	}

	private static ResearchScheduleService scheduleWith(List<ResearchScheduleService.Line> lines,
			boolean ticking) {
		ResearchScheduleService schedule = mock(ResearchScheduleService.class);
		when(schedule.isTicking()).thenReturn(ticking);
		when(schedule.lines(org.mockito.ArgumentMatchers.any())).thenReturn(lines);
		return schedule;
	}

	@Test
	@DisplayName("the reports line carries the schedule as times, and only what went wrong")
	void reportsLineCarriesTheSchedule(@TempDir Path reports) {
		java.time.ZoneId berlin = java.time.ZoneId.of("Europe/Berlin");
		java.time.ZonedDateTime ran = java.time.ZonedDateTime.of(2026, 9, 28, 23, 15, 0, 0, berlin);
		BackgroundStatusService service = service(reports, poller(true, ""), null, true);
		service.setReportSchedule(provider(scheduleWith(List.of(
				new ResearchScheduleService.Line("portfolio", true, ran.plusDays(1).withHour(8)
						.withMinute(0), new ResearchScheduleService.Outcome(ran, "generated"), false),
				// Recurring: it fires again within the day, so its time is a next, not a slot.
				new ResearchScheduleService.Line("pnl", true, ran.plusDays(1), null, true),
				new ResearchScheduleService.Line("market", true, ran.plusDays(1).withHour(22)
						.withMinute(30), new ResearchScheduleService.Outcome(ran,
								"failed: session limit"), false)), true)),
				Clock.fixed(ran.toInstant(), berlin));

		Component line = named(service.components(), "reports");

		assertThat(service.components()).extracting(Component::name)
				.doesNotContain("scheduled-reports");
		assertThat(service.reportTimes()).extracting(BackgroundStatusService.ReportTime::label)
				.containsExactly("brief", "market", "P&L");
		assertThat(line.detail())
				.contains("auto: brief 08:00, market 22:30, P&L next 23:15")
				.contains("market failed: session limit")
				// A success is silent, and no date is spelled out.
				.doesNotContain("generated").doesNotContain("29.09");
	}

	@Test
	@DisplayName("a kind that fires once a day is named by its slot, with no \"next\"")
	void aDailyKindIsNamedByItsSlot(@TempDir Path reports) {
		// The distinction is the whole point of the flag: 08:00 is when the brief runs, while
		// the P&L's time is only the nearest of seventy.
		java.time.ZoneId berlin = java.time.ZoneId.of("Europe/Berlin");
		java.time.ZonedDateTime ran = java.time.ZonedDateTime.of(2026, 9, 28, 23, 15, 0, 0, berlin);
		BackgroundStatusService service = service(reports, poller(true, ""), null, true);
		service.setReportSchedule(provider(scheduleWith(List.of(
				new ResearchScheduleService.Line("portfolio", true, ran.plusDays(1).withHour(8)
						.withMinute(0), null, false)), true)),
				Clock.fixed(ran.toInstant(), berlin));

		assertThat(service.reportTimes()).singleElement()
				.extracting(BackgroundStatusService.ReportTime::time).isEqualTo("08:00");
	}

	@Test
	@DisplayName("a schedule with no timer adds nothing to the reports line")
	void scheduleWithoutATimer(@TempDir Path reports) {
		BackgroundStatusService service = service(reports, poller(true, ""), null, true);
		service.setReportSchedule(provider(scheduleWith(List.of(), false)), Clock.systemUTC());

		assertThat(service.reportTimes()).isEmpty();
		assertThat(named(service.components(), "reports").detail()).doesNotContain("auto:");
	}

	@Test
	@DisplayName("an unreachable symbol is named as retried, never as refused by the provider")
	void unreachableIsNotCalledRefused(@TempDir Path reports) {
		EarningsCalendarRepository calendar = mock(EarningsCalendarRepository.class);
		when(calendar.readRefresh()).thenReturn(Optional.of(new EarningsCalendarRepository.Refresh(
				Instant.parse("2026-10-24T15:01:57Z"), 87, 0, List.of(), List.of("UNH"), null,
				List.of(), List.of(), List.of("UNH"))));

		Component coverage = named(service(reports, poller(true, ""), null, true, null, calendar)
				.components(), "earnings-coverage");

		assertThat(coverage.detail())
				.contains("1 of 87 could not be reached on the last sweep", "UNH")
				.doesNotContain("refused");
	}

	@Test
	@DisplayName("reads switched off in the settings are named as off, not as running")
	void switchedOffReadsAreNamed() {
		BackgroundStatusService service = new BackgroundStatusService(provider(null), provider(null), telegram(true),
				new FinanceClient("key", Duration.ofSeconds(1), Duration.ZERO), provider(scheduled()), true,
				cachingTrades(), mock(EarningsCalendarRepository.class), () -> Duration.ZERO, provider(null),
				provider(null), noReminders(), provider(null), blindPower());
		service.setChecking(() -> false);

		for (String name : List.of("monitor", "trade-history")) {
			Component off = named(service.components(), name);
			assertThat(off.isOperational()).as(name).isFalse();
			assertThat(off.detail()).as(name).contains("switched off");
		}
	}
}
