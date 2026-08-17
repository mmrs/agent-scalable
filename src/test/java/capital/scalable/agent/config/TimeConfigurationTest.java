package capital.scalable.agent.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The clock every component shares is UTC, and nothing may quietly hand out a system-zone one.
 *
 * <p>This is load-bearing rather than tidiness. {@code TradeNormaliserService} builds its refetch
 * cutoff as {@code LocalDateTime.now(clock)} and hands it to the broker as UTC, so a clock carrying
 * the machine's zone silently shortens the window by that offset.
 *
 * <p>It cost a trade: on 17.08.2026 a 3h window reached back one hour in CEST, and a buy that
 * reached the feed later than that was never cached. Every test around it used a UTC clock, so the
 * only thing that could have caught it is a test about the clock itself.
 */
class TimeConfigurationTest {

	private static final AgentProperties.MarketHoursProperties BERLIN =
			new AgentProperties.MarketHoursProperties("Europe/Berlin", LocalTime.of(7, 30),
					LocalTime.of(23, 0), List.of(DayOfWeek.MONDAY));

	@Test
	@DisplayName("the shared clock is UTC, so wall time from it is comparable with the broker's")
	void clockIsUtc() {
		assertThat(new TimeConfiguration().clock().getZone()).isEqualTo(ZoneOffset.UTC);
	}

	@Test
	@DisplayName("the civil zone is the one already configured, not a second one to disagree with")
	void localZoneComesFromMarketHours() {
		AgentProperties properties = mock(AgentProperties.class);
		when(properties.marketHours()).thenReturn(BERLIN);

		assertThat(new TimeConfiguration().localZone(properties))
				.isEqualTo(ZoneId.of("Europe/Berlin"));
	}

	/** Every way to get a clock or a zone that is not the bean and not the configured property. */
	private static final Pattern OWN_CLOCK_OR_ZONE = Pattern.compile(
			"Clock\\.(systemDefaultZone|systemUTC|system)\\(|ZoneId\\.systemDefault\\(\\)"
					+ "|TimeZone\\.getDefault\\(\\)");

	@Test
	@DisplayName("only TimeConfiguration builds a clock or reaches for the machine's zone")
	void nothingBuildsItsOwnClockOrZone() throws IOException {
		try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
			List<String> offenders = files.filter(Files::isRegularFile)
					.filter(file -> file.toString().endsWith(".java"))
					.filter(file -> !file.endsWith("TimeConfiguration.java"))
					.filter(file -> OWN_CLOCK_OR_ZONE.matcher(contents(file)).find())
					.map(Path::toString)
					.toList();

			// The guarantee holds only while the bean is the one source. A clock built in place is
			// how the offset came back last time, and the machine's zone is the same hole one step
			// along — it stamped the report index off a zone the reports it lists never used.
			assertThat(offenders).isEmpty();
		}
	}

	/** {@code Instant.now()} and friends: the JVM's clock, reachable from anywhere, injectable nowhere. */
	private static final Pattern CLOCKLESS_NOW = Pattern.compile(
			"(?:Instant|LocalDate|LocalDateTime|LocalTime|ZonedDateTime|OffsetDateTime)\\.now\\(\\)"
					+ "|System\\.currentTimeMillis\\(\\)");

	@Test
	@DisplayName("no production code reads the time without going through the shared clock")
	void nothingReadsTheTimeOffTheJvmClock() throws IOException {
		try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
			List<String> offenders = files.filter(Files::isRegularFile)
					.filter(file -> file.toString().endsWith(".java"))
					.filter(file -> CLOCKLESS_NOW.matcher(contents(file)).find())
					.map(Path::toString)
					.toList();

			// A zero-argument now() is the bean's blind spot: it compiles, it looks right, and no
			// test with a fixed clock can see it. The usage log stamped every event that way.
			assertThat(offenders).isEmpty();
		}
	}

	/**
	 * Source with comments stripped, so only code counts.
	 *
	 * <p>Naming the offence is how these are explained; scanning the explanation reported the
	 * comment that describes the rule as a breach of it.
	 */
	private static String contents(Path file) {
		try {
			return Files.readString(file)
					.replaceAll("(?s)/\\*.*?\\*/", "")
					.replaceAll("(?m)//.*$", "");
		}
		catch (IOException ex) {
			throw new IllegalStateException("could not read " + file, ex);
		}
	}
}
