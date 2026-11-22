package capital.scalable.agent.schedule;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.schedule.service.MarketHoursService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Both systems count missed cycles, and they must count them identically.
 *
 * <p>Coverage was implemented twice — once in each language — so the market-hours arithmetic is
 * duplicated rather than shared. Duplicated logic is where a cutover silently changes an answer:
 * the port would "pass its tests" while reporting a different outage than the agent it replaced.
 *
 * <p>The frozen cases are chosen for the awkward edges rather than the obvious ones. An inclusive
 * close means a gap opening at 10:00 costs 59 cycles and not 60 — a detail neither implementation
 * announces, and exactly the kind of off-by-one that survives a hundred passing unit tests.
 *
 * <p>Regenerate with {@code python3 tests/parity.py --freeze}.
 */
class CoverageParityTest {

	private static final Path BASELINE =
			Path.of("tests", "baselines", "coverage", "counts.json").toAbsolutePath().normalize();

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static Instant at(String when) {
		return LocalDateTime.parse(when).atZone(BERLIN).toInstant();
	}

	/** The monitor's cadence as its cron: every {@code minutes} minutes, on the minute. */
	private static MarketHoursService marketHoursWith(long minutes) {
		return new MarketHoursService(new AgentProperties(
				new VerdictProperties(
						new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
						TestGates.realert("0.7", "0.5", "1.5", "3.0")),
				new AgentProperties.MonitorProperties("0 */" + minutes + " * * * *", Duration.ofMinutes(15)),
				new AgentProperties.MarketHoursProperties("Europe/Berlin",
						LocalTime.of(7, 30), LocalTime.of(23, 0),
						List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
								DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)), null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")), List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "'Earnings Reaction.html'", 2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90))));
	}

	@Test
	@DisplayName("every frozen missed-cycle count is reproduced exactly")
	void countsMatchThePythonBaseline() throws IOException {
		assertThat(BASELINE)
				.as("frozen coverage baseline is missing — run: python3 tests/parity.py --freeze")
				.isRegularFile();

		JsonNode baseline = new ObjectMapper().readTree(Files.readString(BASELINE));
		MarketHoursService hours = marketHoursWith(baseline.get("interval_minutes").asLong());

		JsonNode cases = baseline.get("cases");
		assertThat(cases.size()).as("a baseline with no cases would pass vacuously").isPositive();

		cases.propertyNames().forEach(name -> {
			JsonNode expected = cases.get(name);
			long actual = hours.missedCycles(
					Optional.of(at(expected.get("last_cycle").asString())),
					at(expected.get("now").asString()));

			assertThat(actual)
					.as("%s: %s -> %s", name, expected.get("last_cycle").asString(),
							expected.get("now").asString())
					.isEqualTo(expected.get("missed").asLong());
		});
	}
}
