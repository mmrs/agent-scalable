package capital.scalable.agent.schedule.service;

import java.util.Set;
import static org.mockito.ArgumentMatchers.eq;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import capital.scalable.agent.ingest.model.DataStored;
import capital.scalable.agent.portfolio.service.AccountValueCaptureService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.portfolio.service.PositionCaptureService;
import capital.scalable.agent.portfolio.service.PriceCaptureService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("what the pages read is kept from every stored snapshot")
class SnapshotCaptureServiceTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-22T21:30:00Z"), ZoneOffset.UTC);

	private final PriceCaptureService prices = mock(PriceCaptureService.class);

	private final AccountValueCaptureService value = mock(AccountValueCaptureService.class);

	private final PositionCaptureService positions = mock(PositionCaptureService.class);

	private final MarketHoursService hours = mock(MarketHoursService.class);

	private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

	private final PortfolioService.Snapshot snapshot = mock(PortfolioService.Snapshot.class);

	private SnapshotCaptureService captures() {
		when(this.hours.dayOf(any())).thenReturn(LocalDate.of(2026, 12, 22));
		when(this.snapshot.issues()).thenReturn(List.of());
		return new SnapshotCaptureService(mock(PortfolioService.class), this.prices, this.value, this.positions,
				this.hours, this.events, CLOCK);
	}

	@Test
	@DisplayName("one capture failing costs neither the others nor the word to open pages")
	void oneFailureIsContained() {
		when(this.hours.isTradingDay(any())).thenReturn(true);
		when(this.prices.capture(any(), any(), any())).thenThrow(new IllegalStateException("no connection"));

		captures().capture(this.snapshot);

		verify(this.value).capture(any(), any(), any(), any());
		verify(this.positions).capture(any(), any(), anyBoolean(), any());
		verify(this.events).publishEvent(any(DataStored.class));
	}

	@Test
	@DisplayName("a read asked for on a weekend writes no account value for that day")
	void weekendHasNoRow() {
		captures().capture(this.snapshot);

		verify(this.value, never()).capture(any(), any(), any(), any());
		verify(this.positions).capture(any(), any(), anyBoolean(), any());
	}

	@Test
	@DisplayName("no holdings beside a watchlist closes no position, unless the total is the cash alone")
	void emptyHoldingsAreABlip() {
		when(this.snapshot.unpricedIsins()).thenReturn(List.of("US0378331005"));
		when(this.snapshot.totalValue()).thenReturn(new BigDecimal("900"));
		when(this.snapshot.cash()).thenReturn(new BigDecimal("100"));
		captures().capture(this.snapshot);
		verify(this.positions).capture(any(), any(), eq(false), any());

		when(this.snapshot.cash()).thenReturn(new BigDecimal("900.00"));
		captures().capture(this.snapshot);
		verify(this.positions).capture(any(), any(), eq(true), any());
	}

	@Test
	@DisplayName("only an issue that names no holding leaves a sale unproven")
	void anUnpricedHoldingIsNoFault() {
		SnapshotCaptureService captures = captures();
		// The second is only watched, so nothing says it is still held.
		when(this.snapshot.unpricedIsins()).thenReturn(List.of("US0378331005", "US67066G1040"));
		when(this.snapshot.totalValue()).thenReturn(BigDecimal.TEN);
		when(this.snapshot.cash()).thenReturn(BigDecimal.TEN);
		when(this.snapshot.issues()).thenReturn(List.of("Apple (US0378331005): no price"));
		captures.capture(this.snapshot);
		verify(this.positions).capture(any(), eq(Set.of("US0378331005")), eq(true), any());

		when(this.snapshot.issues()).thenReturn(List.of("? (?): no price"));
		captures.capture(this.snapshot);
		verify(this.positions).capture(any(), any(), eq(false), any());
	}
}
