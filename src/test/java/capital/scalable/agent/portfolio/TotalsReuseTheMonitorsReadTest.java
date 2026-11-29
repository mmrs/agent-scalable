package capital.scalable.agent.portfolio;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.broker.service.NormaliserService;
import capital.scalable.agent.engine.service.VerdictEngineService;
import capital.scalable.agent.portfolio.service.PortfolioService;


import static org.assertj.core.api.Assertions.assertThat;

/**
 * The projection's totals come from the monitor's own read while it is fresh, so a report every
 * few minutes adds no broker load; a rate limit on 26.11.2026 is why.
 */
@DisplayName("account totals reuse the monitor's fresh snapshot instead of reading again")
class TotalsReuseTheMonitorsReadTest {

	private static final Path FIXTURES = Path.of("tests", "fixtures").toAbsolutePath().normalize();

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			List.of("whoami", "broker holdings", "broker watchlist", "broker overview",
					"broker cash-breakdown"));

	private static final class MovableClock extends Clock {

		private Instant now = Instant.parse("2026-11-26T09:00:00Z");

		private void advance(Duration by) {
			this.now = this.now.plus(by);
		}

		@Override
		public Instant instant() {
			return this.now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneId.of("UTC");
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}

	private static AgentProperties properties() {
		return new AgentProperties(
				new VerdictProperties(new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
						TestGates.realert("0.7", "0.5", "1.5", "3.0")),
				new AgentProperties.MonitorProperties("0 * * * * *", Duration.ofMinutes(15)),
				new AgentProperties.MarketHoursProperties("Europe/Berlin", LocalTime.of(7, 30),
						LocalTime.of(23, 0), List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
								DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)),
				null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")),
						List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd",
						"yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "'Earnings Reaction.html'", 2,
						25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90)));
	}

	@Test
	@DisplayName("within two monitor cycles the snapshot's totals serve, with no broker read")
	void freshSnapshotServes() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		MovableClock clock = new MovableClock();
		AgentProperties properties = properties();
		PortfolioService portfolio = new PortfolioService(client, new NormaliserService(),
				new VerdictEngineService(), new SessionModeDetectorService(), () -> properties,
				InstrumentSettings.of(), "EUR", clock);

		PortfolioService.Snapshot snapshot = portfolio.snapshot();
		long afterSnapshot = client.invocationCount();
		clock.advance(Duration.ofSeconds(90));
		PortfolioService.AccountTotals served = portfolio.totals();

		assertThat(client.invocationCount()).as("no read for a fresh snapshot")
				.isEqualTo(afterSnapshot);
		assertThat(served.total()).isEqualByComparingTo(snapshot.totalValue());
		assertThat(served.cash()).isEqualByComparingTo(snapshot.cash());

		clock.advance(Duration.ofMinutes(1));
		PortfolioService.AccountTotals read = portfolio.totals();

		assertThat(client.invocationCount()).as("past two cycles the broker is read again")
				.isGreaterThan(afterSnapshot);
		assertThat(read.unrealized()).as("the same figure either way")
				.isEqualByComparingTo(served.unrealized());
	}

	@Test
	@DisplayName("with no snapshot yet, the totals are read from the broker")
	void noSnapshotReads() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		AgentProperties properties = properties();
		PortfolioService portfolio = new PortfolioService(client, new NormaliserService(),
				new VerdictEngineService(), new SessionModeDetectorService(), () -> properties,
				InstrumentSettings.of(), "EUR", new MovableClock());

		assertThat(portfolio.totals().total()).isNotNull();
		assertThat(client.invocationCount()).isPositive();
	}
}
