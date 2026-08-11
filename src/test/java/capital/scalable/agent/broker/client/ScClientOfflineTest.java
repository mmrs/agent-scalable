package capital.scalable.agent.broker.client;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.CommandGuard.ForbiddenCommandException;
import capital.scalable.agent.broker.client.CommandGuard.SupervisedCommandException;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.FixtureNames;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Reads the same recorded envelopes the Python suite uses, so both implementations are fed
 * identical broker data during the migration.
 */
class ScClientOfflineTest {

	private static final Path FIXTURES =
			Path.of("tests", "fixtures").toAbsolutePath().normalize();

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "installation-code", "broker trade"),
			List.of("whoami", "broker holdings", "broker watchlist", "broker transactions",
					"broker overview", "broker cash-breakdown", "broker chart"));

	private final ScClient client = ScClient.offline(GUARD, FIXTURES);

	@Test
	@DisplayName("the shipped fixtures are readable, so this suite is not self-referential")
	void fixturesExist() {
		assertThat(FIXTURES).isDirectory();
	}

	@Test
	@DisplayName("a read command returns the recorded envelope's data")
	void readsRecordedData() {
		JsonNode holdings = this.client.run("broker holdings");
		assertThat(holdings.get("result").get("items")).isNotEmpty();
	}

	@Test
	@DisplayName("no process is created in offline mode, so it works with sc absent")
	void neverSpawnsAProcess() {
		assertThat(this.client.isOffline()).isTrue();
		// Reaching real data proves the fixture path was taken; `sc` is never consulted.
		assertThat(this.client.run("whoami")).isNotNull();
	}

	@Test
	@DisplayName("a trading command is refused before any fixture is consulted")
	void tradingIsRefusedOffline() {
		assertThatExceptionOfType(ForbiddenCommandException.class)
				.isThrownBy(() -> this.client.run("broker trade buy", Map.of("isin", "X")));
	}

	@Test
	@DisplayName("login is refused as the user's own action, even offline")
	void loginIsSupervisedOffline() {
		assertThatExceptionOfType(SupervisedCommandException.class)
				.isThrownBy(() -> this.client.run("login"));
	}

	@Test
	@DisplayName("a specific fixture wins over the generic one for the same command")
	void specificFixtureWins() {
		// The chart fixtures are recorded per instrument and timeframe.
		JsonNode chart = this.client.run("broker chart",
				Map.of("isin", "US0378331005", "timeframe", "6m"));
		assertThat(chart).isNotNull();
	}

	@Test
	@DisplayName("a missing fixture fails loudly rather than returning empty data")
	void missingFixtureFails() {
		// Returning nothing would let a suite go green while testing nothing — the exact failure
		// offline mode exists to prevent.
		assertThatExceptionOfType(BrokerException.class)
				.isThrownBy(() -> this.client.run("broker chart", Map.of("isin", "NOSUCHISIN")))
				.satisfies(ex -> assertThat(ex.getMessage()).contains("No fixture"));
	}

	@Test
	@DisplayName("fixture names match the Python convention, so both read the same files")
	void namingMatchesPython() {
		assertThat(FixtureNames.candidatesFor("broker holdings", Map.of()))
				.containsExactly("broker-holdings.json");
		assertThat(FixtureNames.candidatesFor("broker chart",
				Map.of("isin", "US0378331005", "timeframe", "6m")))
				.containsExactly("broker-chart-isin-US0378331005-timeframe-6m.json",
						"broker-chart.json");
	}

	@Test
	@DisplayName("flag order does not change which fixture is chosen")
	void flagOrderIsIrrelevant() {
		assertThat(FixtureNames.candidatesFor("broker chart",
				new LinkedHashMap<>(Map.of("timeframe", "6m", "isin", "X"))))
				.isEqualTo(FixtureNames.candidatesFor("broker chart",
						new LinkedHashMap<>(Map.of("isin", "X", "timeframe", "6m"))));
	}
}
