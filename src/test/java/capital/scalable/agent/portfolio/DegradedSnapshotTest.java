package capital.scalable.agent.portfolio;

import java.time.Clock;
import java.time.DayOfWeek;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.service.NormaliserService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.service.VerdictEngineService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A cosmetic call failing must not cost the user their verdicts.
 *
 * <p>`broker overview` and `broker cash-breakdown` supply a headline total and a cash balance, and
 * nothing in the verdict arithmetic depends on either. They were unguarded here, so one flaky
 * endpoint took down the whole snapshot and a cycle produced no verdicts at all.
 *
 * <p>The running agent wraps both and degrades, which is the behaviour proven against a real
 * account.
 *
 * <p>Holdings and the watchlist are deliberately not tolerated, and the last two cases pin that. A
 * snapshot missing those is not a degraded answer but a wrong one — an empty portfolio reported as
 * though the positions had gone.
 *
 * <p>A missing fixture stands in for a failing endpoint: the offline client raises for a command it
 * has no recording of, which is the same shape as the real one raising for a command that failed.
 */
class DegradedSnapshotTest {

	private static final Path FIXTURES = Path.of("tests", "fixtures").toAbsolutePath().normalize();

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			List.of("whoami", "broker holdings", "broker watchlist", "broker overview",
					"broker cash-breakdown"));

	/** The shipped fixtures with one recording removed, so that command fails. */
	private static PortfolioService withoutFixture(Path dir, String filename) throws IOException {
		try (Stream<Path> files = Files.list(FIXTURES)) {
			for (Path file : files.toList()) {
				Files.copy(file, dir.resolve(file.getFileName()));
			}
		}
		Files.deleteIfExists(dir.resolve(filename));

		ScClient client = ScClient.offline(GUARD, dir);
		AgentProperties properties = new AgentProperties(
				new VerdictProperties(
						new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
						TestGates.realert("0.7", "0.5", "1.5", "3.0")),
				new AgentProperties.MonitorProperties("0 * * * * *", Duration.ofMinutes(15)),
				new AgentProperties.MarketHoursProperties("Europe/Berlin",
						LocalTime.of(7, 30), LocalTime.of(23, 0),
						List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
								DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY,
								DayOfWeek.FRIDAY)), null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")),
						List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "'Earnings Reaction.html'", 2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90)));
		return new PortfolioService(client, new NormaliserService(), new VerdictEngineService(),
				new SessionModeDetectorService(), properties,
				InstrumentSettings.of(), "EUR", Clock.systemUTC());
	}

	@Test
	@DisplayName("verdicts survive an overview failure")
	void overviewFailureDegrades(@TempDir Path dir) throws IOException {
		PortfolioService.Snapshot snapshot =
				withoutFixture(dir, "broker-overview.json").snapshot();

		assertThat(snapshot.verdicts()).isNotEmpty();
		assertThat(snapshot.totalValue()).isNull();   // absent, not invented
	}

	@Test
	@DisplayName("verdicts survive a cash-breakdown failure")
	void cashFailureDegrades(@TempDir Path dir) throws IOException {
		PortfolioService.Snapshot snapshot =
				withoutFixture(dir, "broker-cash-breakdown.json").snapshot();

		assertThat(snapshot.verdicts()).isNotEmpty();
		assertThat(snapshot.cash()).isNull();
	}

	@Test
	@DisplayName("a holdings failure is not tolerated")
	void holdingsFailureIsFatal(@TempDir Path dir) throws IOException {
		// Degrading here would report an empty portfolio as though the positions had gone.
		PortfolioService service = withoutFixture(dir, "broker-holdings.json");

		assertThatThrownBy(service::snapshot).isInstanceOf(BrokerException.class);
	}

	@Test
	@DisplayName("a watchlist failure is not tolerated")
	void watchlistFailureIsFatal(@TempDir Path dir) throws IOException {
		// These are instruments the user asked to be told about; silently dropping them loses a
		// capability with no error.
		PortfolioService service = withoutFixture(dir, "broker-watchlist.json");

		assertThatThrownBy(service::snapshot).isInstanceOf(BrokerException.class);
	}
}
