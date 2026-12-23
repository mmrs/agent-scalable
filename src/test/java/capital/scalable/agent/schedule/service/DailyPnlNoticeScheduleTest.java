package capital.scalable.agent.schedule.service;

import capital.scalable.agent.schedule.repository.CycleStateRepository;
import java.util.Optional;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.PnlNoticeProperties;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.reports.model.Granularity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * When the close notice fires, and — the half that matters — when it refuses to.
 *
 * <p>The gates are the whole safety of the boot tick: the ticker runs at every start, so a
 * weekday restart at 07:25 must produce nothing at all. Invert the close check and every
 * composition test still passes, which is why these are separate.
 */
class DailyPnlNoticeScheduleTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private final AlertDeliveryService delivery = mock(AlertDeliveryService.class);

	private final TradeNormaliserService trades = mock(TradeNormaliserService.class);

	private final CycleStateRepository stamps = mock(CycleStateRepository.class);

	private static final String CRON = "0 15 23 * * *";


	/** Every day announced, amounts on, no sales in the ledger — the gates are what is under test. */
	private DailyPnlNoticeService service() {
		when(this.trades.cachedForLedger())
				.thenReturn(new TradeNormaliserService.CachedLedger(List.of(), Map.of(), 0));
		when(this.delivery.notifyOperationalHtml(anyString()))
				.thenReturn(new AlertDeliveryService.Result(1, 0));

		PnlNoticeProperties properties = new PnlNoticeProperties(true,
				List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
						DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
				true, true, List.of(), Granularity.MONTH);
		return new DailyPnlNoticeService(this.trades, new RealizedLedgerService(),
				this.delivery, properties,
				Clock.fixed(Instant.parse("2026-09-22T21:15:00Z"), ZoneId.of("UTC")), BERLIN,
				LocalTime.of(23, 0), "EUR", this.stamps, CRON);
	}

	private static ZonedDateTime at(String berlinLocal) {
		return ZonedDateTime.parse(berlinLocal).withZoneSameInstant(BERLIN);
	}

	@Test
	@DisplayName("it fires after the close on a market day")
	void firesAfterTheClose() {
		assertThat(service().runIfDue(at("2026-09-22T23:15:00+02:00"))).isTrue();

		verify(this.delivery).notifyOperationalHtml(anyString());
	}

	@Test
	@DisplayName("a daytime start says nothing — the day is still trading")
	void refusesBeforeTheClose() {
		// The boot tick's safety, and the one gate no composition test can reach: the host power
		// cycles on a smart socket and comes back around 07:25 every morning.
		assertThat(service().runIfDue(at("2026-09-22T07:25:00+02:00"))).isFalse();

		verify(this.delivery, never()).notifyOperationalHtml(anyString());
	}

	@Test
	@DisplayName("a day off the configured list never fires, whatever the hour")
	void refusesOutsideTheMarketWeek() {
		// 25.09.2026 is a Friday, 26.09 the Saturday after it.
		assertThat(service().runIfDue(at("2026-09-25T23:15:00+02:00"))).isTrue();
		assertThat(service().runIfDue(at("2026-09-26T23:15:00+02:00"))).isFalse();
	}

	@Test
	@DisplayName("the same day is announced once, however many ticks reach it")
	void announcesADayOnce() {
		DailyPnlNoticeService service = service();

		assertThat(service.runIfDue(at("2026-09-22T23:15:00+02:00"))).isTrue();
		assertThat(service.runIfDue(at("2026-09-22T23:25:00+02:00"))).isFalse();

		verify(this.delivery).notifyOperationalHtml(anyString());
	}

	@Test
	@DisplayName("a send that failed leaves the day unannounced, so a later tick retries it")
	void retriesAfterAFailedSend() {
		DailyPnlNoticeService service = service();
		when(this.delivery.notifyOperationalHtml(anyString()))
				.thenReturn(new AlertDeliveryService.Result(0, 1));

		assertThat(service.runIfDue(at("2026-09-22T23:15:00+02:00"))).isFalse();

		// Marking it announced here would lose the day to one Telegram 5xx, with nothing but an
		// INFO line to say the figure never arrived.
		when(this.delivery.notifyOperationalHtml(anyString()))
				.thenReturn(new AlertDeliveryService.Result(1, 0));
		assertThat(service.runIfDue(at("2026-09-22T23:25:00+02:00"))).isTrue();
	}

	@Test
	@DisplayName("switched off, it is inert")
	void refusesWhenDisabled() {
		PnlNoticeProperties off = new PnlNoticeProperties(false, List.of(DayOfWeek.TUESDAY),
				true, true, List.of(), Granularity.MONTH);
		DailyPnlNoticeService service = new DailyPnlNoticeService(this.trades,
				new RealizedLedgerService(), this.delivery, off,
				Clock.fixed(Instant.parse("2026-09-22T21:15:00Z"), ZoneId.of("UTC")), BERLIN,
				LocalTime.of(23, 0), "EUR", this.stamps, CRON);

		assertThat(service.runIfDue(at("2026-09-22T23:15:00+02:00"))).isFalse();

		verify(this.delivery, never()).notifyOperationalHtml(anyString());
	}

	@Test
	@DisplayName("a changed day list applies to the next run, with no restart")
	void daysAreReadAtEachRun() {
		service();
		var current = new java.util.concurrent.atomic.AtomicReference<>(new PnlNoticeProperties(true,
				List.of(DayOfWeek.FRIDAY), true, true, List.of(), Granularity.MONTH));
		DailyPnlNoticeService service = new DailyPnlNoticeService(this.trades,
				new RealizedLedgerService(), this.delivery, current::get,
				Clock.fixed(Instant.parse("2026-09-22T21:15:00Z"), ZoneId.of("UTC")), BERLIN,
				() -> LocalTime.of(23, 0), "EUR", this.stamps, CRON);

		assertThat(service.runIfDue(at("2026-09-22T23:15:00+02:00"))).as("Tuesday, not listed").isFalse();
		current.set(new PnlNoticeProperties(true, List.of(DayOfWeek.TUESDAY), true, true, List.of(),
				Granularity.MONTH));
		assertThat(service.runIfDue(at("2026-09-22T23:15:00+02:00"))).as("Tuesday, now listed").isTrue();
	}

	@Test
	@DisplayName("a moved market close reaches the notice's gate without a restart")
	void closeIsReadLive() {
		service();
		when(this.delivery.notifyOperationalHtml(anyString()))
				.thenReturn(new AlertDeliveryService.Result(1, 0));
		var close = new java.util.concurrent.atomic.AtomicReference<>(LocalTime.of(23, 0));
		DailyPnlNoticeService service = new DailyPnlNoticeService(this.trades,
				new RealizedLedgerService(), this.delivery, () -> new PnlNoticeProperties(true,
						List.of(DayOfWeek.TUESDAY), true, true, List.of(), Granularity.MONTH),
				Clock.fixed(Instant.parse("2026-09-22T20:30:00Z"), ZoneId.of("UTC")), BERLIN, close::get,
				"EUR", this.stamps, "0 30 22 * * *");

		assertThat(service.runIfDue(at("2026-09-22T22:30:00+02:00"))).as("before the 23:00 close").isFalse();
		close.set(LocalTime.of(22, 0));
		assertThat(service.runIfDue(at("2026-09-22T22:30:00+02:00"))).as("after the moved close").isTrue();
	}

	@Test
	@DisplayName("a start after the close waits for the notice's own time, and one after it was sent repeats nothing")
	void aLateRestartNeitherHurriesNorRepeats() {
		assertThat(service().runIfDue(at("2026-09-22T23:02:00+02:00"))).as("before the last sync").isFalse();
		assertThat(service().runIfDue(at("2026-09-22T23:15:00+02:00"))).isTrue();
		verify(this.stamps).recordPnlNotice(Instant.parse("2026-09-22T21:15:00Z"));

		when(this.stamps.lastPnlNotice()).thenReturn(Optional.of(Instant.parse("2026-09-22T21:15:00Z")));
		assertThat(service().runIfDue(at("2026-09-22T23:40:00+02:00"))).as("a new process, same evening").isFalse();
	}
}
