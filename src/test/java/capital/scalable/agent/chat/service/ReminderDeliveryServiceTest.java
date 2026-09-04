package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.PriceSource;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.portfolio.service.PriceWindowService;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderCard;
import capital.scalable.agent.reminders.model.ReminderState;
import capital.scalable.agent.reminders.service.ReminderDelivery.Outcome;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Delivering a reminder: what the banner says, and which day the figures are measured from.
 *
 * <p>Both were wrong once and neither was pinned. The banner said "reports" for a named date that
 * has no report, and the price windows were measured from today rather than from the bar's own
 * day — which made every weekend delivery read {@code +0.00%}.
 */
class ReminderDeliveryServiceTest {

	private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

	private static final String ISIN = "US24703L2025";

	private final AlertDeliveryService alerts = mock(AlertDeliveryService.class);

	private final InstrumentRepository instruments = mock(InstrumentRepository.class);

	private final PriceHistoryRepository history = mock(PriceHistoryRepository.class);

	private final PriceWindowService windows = mock(PriceWindowService.class);

	private ReminderDeliveryService service(LocalDate today) {
		Clock clock = Clock.fixed(today.atStartOfDay(ZONE).plusHours(12).toInstant(), ZONE);
		return new ReminderDeliveryService(this.alerts, this.instruments, this.history,
				this.windows, ZONE, clock);
	}

	private static ReminderEntity reminder(AnchorKind anchor, String isin) {
		return new ReminderEntity("r1", isin, "Watch the margin line.", anchor,
				anchor == AnchorKind.AT ? Instant.parse("2026-11-23T20:00:00Z") : null,
				anchor == AnchorKind.AT ? null : 0, LocalTime.of(21, 0), 1, 0, null, null,
				ReminderState.PENDING, null, "test", null, null);
	}

	private static ReminderCard card(AnchorKind anchor, String isin) {
		return new ReminderCard(reminder(anchor, isin), LocalDate.of(2026, 11, 23), 1, false, false,
				null);
	}

	private static PriceBar bar(LocalDate day) {
		return new PriceBar(ISIN, day, null, null, null, new BigDecimal("404.75"), "EUR", null,
				null, PriceSource.OBSERVED, null);
	}

	private void withBar(LocalDate day) {
		when(this.history.latestOnOrBefore(anyString(), any())).thenReturn(Optional.of(bar(day)));
		PriceWindowService.PriceView view = mock(PriceWindowService.PriceView.class);
		when(view.changesFor(anyString())).thenReturn(List.of());
		when(view.extremesFor(anyString())).thenReturn(Map.of());
		when(this.windows.viewFor(any(), any())).thenReturn(view);
	}

	private LocalAlertTextService.Banner deliveredBanner() {
		ArgumentCaptor<LocalAlertTextService.Banner> banner =
				ArgumentCaptor.forClass(LocalAlertTextService.Banner.class);
		verify(this.alerts).deliverReminder(anyString(), banner.capture());
		return banner.getValue();
	}

	@Test
	@DisplayName("windows are measured from the bar's own day, not from today")
	void figuresAreMeasuredFromTheBarsDay() {
		LocalDate observed = LocalDate.of(2026, 11, 20);
		withBar(observed);
		when(this.instruments.find(ISIN)).thenReturn(Optional.empty());
		when(this.alerts.deliverReminder(anyString(), any()))
				.thenReturn(AlertDeliveryService.Delivery.SENT);

		// Delivered on the Sunday; the newest bar is the Friday before it.
		service(LocalDate.of(2026, 11, 22)).deliver(card(AnchorKind.BEFORE_EARNINGS, ISIN));

		ArgumentCaptor<LocalDate> asOf = ArgumentCaptor.forClass(LocalDate.class);
		verify(this.windows).viewFor(any(), asOf.capture());
		assertThat(asOf.getValue())
				.as("measured from today, the 1d baseline is the bar itself and reports +0.00%")
				.isEqualTo(observed);
	}

	@Test
	@DisplayName("a named date is not described as reporting")
	void aNamedDateDoesNotReport() {
		withBar(LocalDate.of(2026, 11, 23));
		when(this.instruments.find(ISIN)).thenReturn(Optional.empty());
		when(this.alerts.deliverReminder(anyString(), any()))
				.thenReturn(AlertDeliveryService.Delivery.SENT);

		service(LocalDate.of(2026, 11, 23)).deliver(card(AnchorKind.AT, ISIN));

		assertThat(deliveredBanner().title())
				.as("only an earnings anchor reports; a named date has no report")
				.doesNotContain("reports")
				.contains("·");
	}

	@Test
	@DisplayName("an earnings anchor does say the instrument reports")
	void anEarningsAnchorReports() {
		withBar(LocalDate.of(2026, 11, 23));
		when(this.instruments.find(ISIN)).thenReturn(Optional.empty());
		when(this.alerts.deliverReminder(anyString(), any()))
				.thenReturn(AlertDeliveryService.Delivery.SENT);

		service(LocalDate.of(2026, 11, 23)).deliver(card(AnchorKind.BEFORE_EARNINGS, ISIN));

		assertThat(deliveredBanner().title()).contains("reports");
	}

	@Test
	@DisplayName("a reminder naming no instrument still goes out, and reads no price")
	void anInstantWithNoInstrumentStillDelivers() {
		when(this.alerts.deliverReminder(anyString(), any()))
				.thenReturn(AlertDeliveryService.Delivery.SENT);

		Outcome outcome = service(LocalDate.of(2026, 11, 23)).deliver(card(AnchorKind.AT, null));

		assertThat(outcome).isEqualTo(Outcome.DELIVERED);
		verify(this.history, never()).latestOnOrBefore(anyString(), any());
		verify(this.windows, never()).viewFor(any(), any());
	}

	@Test
	@DisplayName("a suppressed send is owed to nobody; a failed one is still owed")
	void deliveryOutcomesAreDistinct() {
		withBar(LocalDate.of(2026, 11, 23));
		when(this.instruments.find(ISIN)).thenReturn(Optional.empty());

		when(this.alerts.deliverReminder(anyString(), any()))
				.thenReturn(AlertDeliveryService.Delivery.SUPPRESSED);
		assertThat(service(LocalDate.of(2026, 11, 23)).deliver(card(AnchorKind.AT, ISIN)))
				.isEqualTo(Outcome.SUPPRESSED);

		when(this.alerts.deliverReminder(anyString(), any()))
				.thenReturn(AlertDeliveryService.Delivery.FAILED);
		assertThat(service(LocalDate.of(2026, 11, 23)).deliver(card(AnchorKind.AT, ISIN)))
				.as("a failure leaves the reminder owed, so it is retried while the window is open")
				.isEqualTo(Outcome.FAILED);
	}
}
