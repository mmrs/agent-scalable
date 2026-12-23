package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.VerdictProperties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A resident process on a laptop is suspended, not running. Detecting that by persisted timestamp
 * is what keeps the behaviour identical on every platform.
 */
class MarketHoursServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static MarketHoursService hours() {
		return new MarketHoursService(properties("0 * * * * *"));
	}

	private static AgentProperties properties(String cron) {
		return new AgentProperties(
				new VerdictProperties(null, null, null, null),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(15)), AgentProperties.IngestProperties.every(cron),
				new AgentProperties.MarketHoursProperties("Europe/Berlin",
						LocalTime.of(7, 30), LocalTime.of(23, 0),
						List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
								DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)), null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")), List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output", 2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90)));
	}

	private static Instant berlin(String localDateTime) {
		return LocalDateTime.parse(localDateTime).atZone(BERLIN).toInstant();
	}

	@Nested
	@DisplayName("the window")
	class Window {

		@Test
		@DisplayName("a weekday inside the window runs")
		void weekdayRuns() {
			assertThat(hours().decide(berlin("2026-08-07T10:00:00")).shouldRun()).isTrue();
		}

		@Test
		@DisplayName("a weekend does not, and says which day")
		void weekendSkips() {
			MarketHoursService.Decision decision = hours().decide(berlin("2026-08-08T10:00:00"));

			assertThat(decision.shouldRun()).isFalse();
			assertThat(decision.reason()).contains("sat");
		}

		@Test
		@DisplayName("before the open and after the close do not run")
		void outsideHoursSkips() {
			assertThat(hours().decide(berlin("2026-08-07T07:29:00")).shouldRun()).isFalse();
			assertThat(hours().decide(berlin("2026-08-07T23:01:00")).shouldRun()).isFalse();
		}

		@Test
		@DisplayName("the opening and closing minutes are inside the window")
		void boundariesAreInclusive() {
			assertThat(hours().decide(berlin("2026-08-07T07:30:00")).shouldRun()).isTrue();
			assertThat(hours().decide(berlin("2026-08-07T23:00:00")).shouldRun()).isTrue();
			assertThat(hours().decide(berlin("2026-08-07T23:00:00").plusMillis(5)).shouldRun()).as("as a timer fires").isTrue();
		}

		@Test
		@DisplayName("the window follows the configured zone, not the host's")
		void zoneIsExplicit() {
			// 06:00 UTC is 08:00 in Berlin — inside the window only if the zone is honoured.
			assertThat(hours().decide(Instant.parse("2026-08-07T06:00:00Z")).shouldRun()).isTrue();
			// 05:00 UTC is 07:00 in Berlin — before the open.
			assertThat(hours().decide(Instant.parse("2026-08-07T05:00:00Z")).shouldRun()).isFalse();
		}

		@Test
		@DisplayName("a skipped cycle always says why")
		void skipsAreExplained() {
			assertThat(hours().decide(berlin("2026-08-08T10:00:00")).reason()).isNotBlank();
			assertThat(hours().decide(berlin("2026-08-07T03:00:00")).reason()).isNotBlank();
		}
	}

	@Nested
	@DisplayName("missed cycles")
	class Missed {

		@Test
		@DisplayName("no prior run means nothing was missed")
		void neverRunMissesNothing() {
			assertThat(hours().missedCycles(Optional.empty(), berlin("2026-08-07T10:00:00")))
					.isZero();
		}

		@Test
		@DisplayName("a gap inside market hours is counted")
		void gapIsCounted() {
			// Ten minutes of one-minute cycles.
			assertThat(hours().missedCycles(Optional.of(berlin("2026-08-07T10:00:00")),
					berlin("2026-08-07T10:10:00"))).isEqualTo(9);
		}

		@Test
		@DisplayName("completion jitter within half an interval is not a missed cycle")
		void jitterIsNotMissed() {
			// The stamp is taken after the broker snapshot, so consecutive cycles sit a few
			// hundred milliseconds apart from exactly one interval. That is not an outage.
			assertThat(hours().missedCycles(Optional.of(berlin("2026-08-07T10:00:00")),
					berlin("2026-08-07T10:01:15"))).isZero();
			// A genuinely skipped cycle — two intervals gone by — still counts.
			assertThat(hours().missedCycles(Optional.of(berlin("2026-08-07T10:00:00")),
					berlin("2026-08-07T10:02:15"))).isEqualTo(1);
		}

		@Test
		@DisplayName("an overnight gap counts only the cycles that would have run")
		void overnightIsNotHundreds() {
			// Friday 22:55 to Monday 07:35: a weekend plus two nights. Only the few minutes
			// inside Monday's window were ever going to run.
			long missed = hours().missedCycles(Optional.of(berlin("2026-08-07T22:55:00")),
					berlin("2026-08-10T07:35:00"));

			assertThat(missed).isLessThan(15);
			assertThat(missed).isPositive();
		}

		@Test
		@DisplayName("a weekend alone reports nothing missed")
		void weekendMissesNothing() {
			assertThat(hours().missedCycles(Optional.of(berlin("2026-08-08T10:00:00")),
					berlin("2026-08-09T10:00:00"))).isZero();
		}

		@Test
		@DisplayName("a future timestamp is a clock change, not a missed cycle")
		void futureTimestampIsNotMissed() {
			assertThat(hours().missedCycles(Optional.of(berlin("2026-08-07T12:00:00")),
					berlin("2026-08-07T10:00:00"))).isZero();
		}

		@Test
		@DisplayName("a very old timestamp reports a lot without walking months of intervals")
		void ancientTimestampIsCapped() {
			long missed = hours().missedCycles(Optional.of(berlin("2020-01-01T10:00:00")),
					berlin("2026-08-07T10:00:00"));

			assertThat(missed).isEqualTo(MarketHoursService.MISSED_CEILING);
		}
	}

	@Test
	@DisplayName("a cadence changed while running is the one missed cycles are counted in")
	void changedCadenceCountsAtOnce() {
		AtomicReference<AgentProperties> live = new AtomicReference<>(properties("0 * * * * *"));
		MarketHoursService hours = new MarketHoursService(live::get);
		Instant last = berlin("2026-08-07T10:00:00");
		Instant now = berlin("2026-08-07T10:10:00");
		assertThat(hours.missedCycles(Optional.of(last), now)).isPositive();

		live.set(properties("0 */10 * * * *"));

		assertThat(hours.missedCycles(Optional.of(last), now)).isZero();
	}
}
