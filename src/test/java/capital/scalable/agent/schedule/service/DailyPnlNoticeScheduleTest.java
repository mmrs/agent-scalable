package capital.scalable.agent.schedule.service;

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

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.PnlNoticeProperties;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.reports.model.PnlReport;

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

	private final ScClient client = mock(ScClient.class);

	/** Every day announced, amounts on, no sales in the ledger — the gates are what is under test. */
	private DailyPnlNoticeService service() {
		when(this.trades.cachedForLedger(this.client))
				.thenReturn(new TradeNormaliserService.CachedLedger(List.of(), Map.of(), 0));
		when(this.delivery.notifyOperationalHtml(anyString()))
				.thenReturn(new AlertDeliveryService.Result(1, 0));

		PnlNoticeProperties properties = new PnlNoticeProperties(true,
				List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
						DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
				true, true, List.of(), PnlReport.Granularity.MONTH);
		return new DailyPnlNoticeService(this.trades, this.client, new RealizedLedgerService(),
				this.delivery, properties,
				Clock.fixed(Instant.parse("2026-09-22T21:15:00Z"), ZoneId.of("UTC")), BERLIN,
				LocalTime.of(23, 0), "EUR");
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
				true, true, List.of(), PnlReport.Granularity.MONTH);
		DailyPnlNoticeService service = new DailyPnlNoticeService(this.trades, this.client,
				new RealizedLedgerService(), this.delivery, off,
				Clock.fixed(Instant.parse("2026-09-22T21:15:00Z"), ZoneId.of("UTC")), BERLIN,
				LocalTime.of(23, 0), "EUR");

		assertThat(service.runIfDue(at("2026-09-22T23:15:00+02:00"))).isFalse();

		verify(this.delivery, never()).notifyOperationalHtml(anyString());
	}
}
