package capital.scalable.agent.holdings.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("a holding's last and next report")
class HoldingsBrowserServiceTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);

	private final EarningsCalendarRepository calendar = mock(EarningsCalendarRepository.class);

	private final HoldingsBrowserService holdings = new HoldingsBrowserService(null, null, null, null, null,
			this.calendar, null);

	private static Entry on(LocalDate date, String actual) {
		return new Entry("X", "US1", "X", date, null, actual == null ? null : new BigDecimal(actual), Instant.EPOCH);
	}

	@Test
	@DisplayName("today's report is the next one until its result is out, then the last")
	void todaysReportMovesOnceItIsOut() {
		LocalDate before = TODAY.minusMonths(3);
		LocalDate after = TODAY.plusMonths(3);
		when(this.calendar.latestOnOrBefore("US1", TODAY.minusDays(1))).thenReturn(Optional.of(on(before, "1")));
		when(this.calendar.earliestAfter("US1", TODAY.plusDays(1))).thenReturn(Optional.of(on(after, null)));

		when(this.calendar.latestOnOrBefore("US1", TODAY)).thenReturn(Optional.of(on(TODAY, null)));
		when(this.calendar.earliestAfter("US1", TODAY)).thenReturn(Optional.of(on(TODAY, null)));
		assertThat(this.holdings.lastReport("US1", TODAY).orElseThrow().date()).isEqualTo(before);
		assertThat(this.holdings.nextReport("US1", TODAY).orElseThrow().date()).isEqualTo(TODAY);

		when(this.calendar.latestOnOrBefore("US1", TODAY)).thenReturn(Optional.of(on(TODAY, "2")));
		when(this.calendar.earliestAfter("US1", TODAY)).thenReturn(Optional.of(on(TODAY, "2")));
		assertThat(this.holdings.lastReport("US1", TODAY).orElseThrow().date()).isEqualTo(TODAY);
		assertThat(this.holdings.nextReport("US1", TODAY).orElseThrow().date()).isEqualTo(after);
	}
}
