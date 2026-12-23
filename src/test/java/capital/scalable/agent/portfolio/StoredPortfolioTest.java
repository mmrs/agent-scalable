package capital.scalable.agent.portfolio;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.ingest.IngestFixtures;
import capital.scalable.agent.portfolio.service.PortfolioService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What every reader of the portfolio costs at the broker: nothing. The ingest read the fixtures in
 * once, and the portfolio, its totals and its stamp are taken from what it stored.
 */
@DisplayName("the portfolio reads the store and never the broker")
class StoredPortfolioTest {

	private static final String DATABASE = "agent_stored_portfolio_test";

	private static final Path FIXTURES = Path.of("tests", "fixtures").toAbsolutePath().normalize();

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			List.of("whoami", "broker holdings", "broker watchlist", "broker overview", "broker cash-breakdown"));

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-19T10:00:00Z"), ZoneOffset.UTC);

	private static AgentProperties properties() {
		return new AgentProperties(
				new VerdictProperties(new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
						TestGates.realert("0.7", "0.5", "1.5", "3.0")),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(15)), AgentProperties.IngestProperties.every("0 * * * * *"),
				new AgentProperties.MarketHoursProperties("Europe/Berlin", LocalTime.of(7, 30),
						LocalTime.of(23, 0), List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
								DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)),
				null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")),
						List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output", 2,
						25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90)));
	}

	@Test
	@DisplayName("with nothing stored, the snapshot says so, the mode is UNKNOWN and no figure is invented")
	void nothingStored() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		try (IngestFixtures fixtures = new IngestFixtures(DATABASE, client, CLOCK)) {
			fixtures.reset();
			PortfolioService portfolio = fixtures.portfolio(properties());
			long before = client.invocationCount();

			PortfolioService.Snapshot snapshot = portfolio.snapshot();
			PortfolioService.AccountTotals totals = portfolio.totals();

			assertThat(snapshot.issues()).containsExactly(PortfolioService.NOTHING_STORED);
			assertThat(snapshot.holdings()).isEmpty();
			assertThat(snapshot.totalValue()).isNull();
			assertThat(snapshot.sessionMode()).isEqualTo(SessionMode.UNKNOWN);
			assertThat(totals.total()).isNull();
			assertThat(totals.cash()).isNull();
			assertThat(totals.unrealized()).isNull();
			assertThat(totals.unpriced()).isNull();
			assertThat(client.invocationCount()).isEqualTo(before);
		}
	}

	@Test
	@DisplayName("after one ingest, the snapshot, totals and stamp cost no broker call")
	void readersCostNothing() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		try (IngestFixtures fixtures = new IngestFixtures(DATABASE, client, CLOCK)) {
			fixtures.reset();
			fixtures.snapshot.ingest();
			PortfolioService portfolio = fixtures.portfolio(properties());
			long afterIngest = client.invocationCount();

			PortfolioService.Snapshot snapshot = portfolio.snapshot();
			PortfolioService.AccountTotals totals = portfolio.totals();
			portfolio.stamp();

			assertThat(client.invocationCount()).as("no read for any reader").isEqualTo(afterIngest);
			assertThat(snapshot.verdicts()).isNotEmpty();
			assertThat(snapshot.watchlist()).isNotEmpty();
			assertThat(totals.total()).isEqualByComparingTo("48269.82");
			assertThat(totals.cash()).isEqualByComparingTo("3180.22");
			assertThat(totals.stamp().agentMode()).isEqualTo("MONITOR");
			assertThat(totals.unrealized()).isNotNull();
			assertThat(totals.unpriced()).isNotNull();
			assertThat(snapshot.totalValue()).isEqualByComparingTo(totals.total());
		}
	}

	@Test
	@DisplayName("the stamp carries the stored session mode once a check has been stored")
	void stampCarriesTheStoredMode() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		try (IngestFixtures fixtures = new IngestFixtures(DATABASE, client, CLOCK)) {
			fixtures.reset();
			PortfolioService portfolio = fixtures.portfolio(properties());
			assertThat(portfolio.stamp().sessionMode()).isEqualTo(SessionMode.UNKNOWN);

			fixtures.session.ingest();

			assertThat(portfolio.stamp().sessionMode()).isEqualTo(fixtures.modes.mode());
		}
	}
}
