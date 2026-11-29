package capital.scalable.agent.portfolio;

import java.time.Clock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.NormaliserService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.portfolio.service.PortfolioService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the projection costs at the broker: the total, the cash balance, the holdings and the mode
 * check.
 *
 * <p>The guard admits nothing else, so a watchlist or transaction read here fails the test before
 * any process exists, rather than being counted after the fact.
 */
class AccountTotalsTest {

	private static final Path FIXTURES = Path.of("tests", "fixtures").toAbsolutePath().normalize();

	private static final CommandGuard TOTALS_ONLY = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			List.of("whoami", "broker overview", "broker cash-breakdown", "broker holdings"));

	private static PortfolioService portfolio(ScClient client) {
		return new PortfolioService(client, new NormaliserService(), null,
				new SessionModeDetectorService(), null, null, "EUR", Clock.systemUTC());
	}

	@Test
	@DisplayName("reads the total, cash balance and holdings, and nothing that touches transactions")
	void readsOnlyTheTotals() {
		ScClient client = ScClient.offline(TOTALS_ONLY, FIXTURES);
		long before = client.invocationCount();

		PortfolioService.AccountTotals totals = portfolio(client).totals();

		assertThat(totals.total()).isEqualByComparingTo("48269.82");
		assertThat(totals.cash()).isEqualByComparingTo("3180.22");
		assertThat(totals.stamp().agentMode()).isEqualTo("MONITOR");
		assertThat(totals.unrealized()).isNotNull();
		assertThat(totals.unpriced()).isNotNull();
		// The three reads, and at most the mode check beside them.
		assertThat(client.invocationCount() - before).isBetween(3L, 4L);
	}

	@Test
	@DisplayName("a failed total read is null, never zero, and the cash balance still arrives")
	void failedTotalIsNull(@TempDir Path dir) throws IOException {
		try (Stream<Path> files = Files.list(FIXTURES)) {
			for (Path file : files.toList()) {
				Files.copy(file, dir.resolve(file.getFileName()));
			}
		}
		Files.delete(dir.resolve("broker-overview.json"));

		PortfolioService.AccountTotals totals =
				portfolio(ScClient.offline(TOTALS_ONLY, dir)).totals();

		assertThat(totals.total()).isNull();
		assertThat(totals.cash()).isEqualByComparingTo("3180.22");
	}

	@Test
	@DisplayName("a failed holdings read leaves unrealized unknown, and the totals still arrive")
	void failedHoldingsLeaveUnrealizedUnknown(@TempDir Path dir) throws IOException {
		try (Stream<Path> files = Files.list(FIXTURES)) {
			for (Path file : files.toList()) {
				Files.copy(file, dir.resolve(file.getFileName()));
			}
		}
		Files.delete(dir.resolve("broker-holdings.json"));

		PortfolioService.AccountTotals totals =
				portfolio(ScClient.offline(TOTALS_ONLY, dir)).totals();

		assertThat(totals.unrealized()).isNull();
		assertThat(totals.unpriced()).isNull();
		assertThat(totals.total()).isEqualByComparingTo("48269.82");
	}
}
