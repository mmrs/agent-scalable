package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.service.EarningsCalendarSweepService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * When the daily sweep actually runs, and when it declines to.
 *
 * <p>The rate clock restarts with the process, so without a guard every deploy re-sweeps a
 * calendar it already holds — five restarts in one afternoon cost about four hundred provider
 * requests that bought nothing.
 */
@DisplayName("the earnings calendar schedule")
class EarningsCalendarScheduleServiceTest {

	private static final Instant NOW = Instant.parse("2026-08-19T12:00:00Z");

	private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

	/** A sweep that records whether it was asked to run. */
	private static final class CountingSweep extends EarningsCalendarSweepService {

		private int runs;

		CountingSweep() {
			super(null, null, null, null, null, null, null);
		}

		@Override
		public Swept sweep() {
			this.runs++;
			return new Swept(83, 250, List.of(), List.of("NEW.DE"), List.of("SCWX.L"), "ok",
					LocalDate.of(2027, 6, 9), List.of());
		}
	}

	/** Captures coverage notices instead of sending them. */
	private static final class CapturingDelivery extends AlertDeliveryService {

		private final List<List<String>> notices = new ArrayList<>();

		CapturingDelivery() {
			super(null, null, null, "chat", "EUR", null);
		}

		@Override
		public Result deliverCoverageGap(List<String> symbols) {
			this.notices.add(symbols);
			return new Result(symbols.isEmpty() ? 0 : 1, 0);
		}
	}

	private static EarningsProperties settings() {
		return new EarningsProperties(true, List.of(), List.of(), null, Duration.ofMinutes(1),
				BigDecimal.ZERO, true, true,
				new EarningsProperties.CalendarProperties(Duration.ofDays(300),
						Duration.ofDays(1825), Duration.ofDays(7), Duration.ofHours(24),
						Duration.ofHours(1), Duration.ofHours(36), Duration.ofDays(45),
						Duration.ofDays(75), Duration.ofDays(120)));
	}

	private static EarningsCalendarRepository sweptAgo(Duration ago) {
		EarningsCalendarRepository calendar = mock(EarningsCalendarRepository.class);
		when(calendar.readRefresh()).thenReturn(Optional.of(
				new EarningsCalendarRepository.Refresh(NOW.minus(ago), 83, 0, List.of(), List.of(),
						LocalDate.of(2027, 6, 9), List.of())));
		return calendar;
	}

	private static EarningsCalendarScheduleService schedule(CountingSweep sweep,
			CapturingDelivery delivery, EarningsCalendarRepository calendar) {
		return new EarningsCalendarScheduleService(sweep, delivery, calendar, settings(), CLOCK);
	}

	@Test
	@DisplayName("a restart does not re-sweep a calendar swept an hour ago")
	void restartDoesNotResweep() {
		CountingSweep sweep = new CountingSweep();

		schedule(sweep, new CapturingDelivery(), sweptAgo(Duration.ofHours(1))).sweep();

		assertThat(sweep.runs).isZero();
	}

	@Test
	@DisplayName("the sweep runs once the interval has passed")
	void runsAfterTheInterval() {
		CountingSweep sweep = new CountingSweep();

		schedule(sweep, new CapturingDelivery(), sweptAgo(Duration.ofHours(25))).sweep();

		assertThat(sweep.runs).isEqualTo(1);
	}

	@Test
	@DisplayName("a cold calendar is swept immediately, however recently the process started")
	void coldCalendarIsSweptAtOnce() {
		// The case the boot-time run exists for: a fresh deployment has nothing to answer with,
		// and waiting a day for the next tick would leave every question answered "cold".
		EarningsCalendarRepository cold = mock(EarningsCalendarRepository.class);
		when(cold.readRefresh()).thenReturn(Optional.empty());
		CountingSweep sweep = new CountingSweep();

		schedule(sweep, new CapturingDelivery(), cold).sweep();

		assertThat(sweep.runs).isEqualTo(1);
	}

	@Test
	@DisplayName("a skipped run delivers no coverage notice")
	void skippedRunSaysNothing() {
		// The notice belongs to a sweep that looked. Announcing one from a run that declined to
		// look would report a gap nobody had just observed.
		CapturingDelivery delivery = new CapturingDelivery();

		schedule(new CountingSweep(), delivery, sweptAgo(Duration.ofHours(1))).sweep();

		assertThat(delivery.notices).isEmpty();
	}

	@Test
	@DisplayName("a run that swept reports what newly lost coverage")
	void sweepReportsNewGaps() {
		CapturingDelivery delivery = new CapturingDelivery();

		schedule(new CountingSweep(), delivery, sweptAgo(Duration.ofHours(25))).sweep();

		assertThat(delivery.notices).containsExactly(List.of("NEW.DE"));
	}

	@Test
	@DisplayName("a failing sweep is contained, so the schedule keeps its next tick")
	void failureIsContained() {
		// A throwing scheduled task is never rescheduled, which would freeze the calendar with no
		// signal beyond answers slowly ageing into "stale".
		EarningsCalendarSweepService throwing = new EarningsCalendarSweepService(null, null, null,
				null, null, null, null) {
			@Override
			public Swept sweep() {
				throw new IllegalStateException("provider down");
			}
		};

		EarningsCalendarScheduleService schedule = new EarningsCalendarScheduleService(throwing,
				new CapturingDelivery(), sweptAgo(Duration.ofHours(25)), settings(), CLOCK);

		assertThatCode(schedule::sweep).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a tick between sweeps costs a marker read and nothing more")
	void tickBetweenSweepsIsCheap() {
		// The point of ticking hourly rather than daily: restarts stop mattering, because the
		// decision is taken per tick against the marker instead of by a timer the process owns.
		CountingSweep sweep = new CountingSweep();
		EarningsCalendarScheduleService schedule = schedule(sweep, new CapturingDelivery(),
				sweptAgo(Duration.ofHours(3)));

		schedule.sweep();
		schedule.sweep();
		schedule.sweep();

		assertThat(sweep.runs)
				.as("no tick inside the interval may sweep, however many of them there are")
				.isZero();
	}

	@Test
	@DisplayName("a marker stamped in the future sweeps rather than skipping for ever")
	void futureMarkerDoesNotDisableSweeping() {
		// Unguarded, the negative elapsed time compares under any interval and every tick skips,
		// so one bad timestamp stops sweeping until real time overtakes it. A marker ahead of now
		// is untrustworthy, not fresh — sweeping costs one pass and rewrites it with a sane time.
		CountingSweep sweep = new CountingSweep();

		schedule(sweep, new CapturingDelivery(), sweptAgo(Duration.ofHours(-48))).sweep();

		assertThat(sweep.runs).isEqualTo(1);
	}
}
