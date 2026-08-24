package capital.scalable.agent.schedule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every scheduled ticker is also run once at boot.
 *
 * <p>The boot ticks exist because a schedule alone leaves a window in which a cold store answers
 * wrongly — up to the monitor's interval for a cycle, and up to a day for the calendar sweep.
 *
 * <p>A ticker added later without one reopens exactly that window, and nothing else notices: the
 * schedule works, the tests pass, and the gap only shows after a deploy.
 *
 * <p>Read from the source rather than the context, because the claim is about what the code says
 * to do at boot, not about what a particular wiring happened to provide.
 */
class EveryTickerRunsAtBootTest {

	private static final Path SERVICES =
			Path.of("src/main/java/capital/scalable/agent/schedule/service");

	private static final Path CONFIGURATION = Path.of(
			"src/main/java/capital/scalable/agent/schedule/config/ScheduleConfiguration.java");

	private static String read(Path path) {
		try {
			return Files.readString(path);
		}
		catch (IOException ex) {
			throw new IllegalStateException("could not read " + path, ex);
		}
	}

	/** Classes under schedule/service carrying a {@code @Scheduled} method. */
	private static List<String> tickers() {
		try (Stream<Path> files = Files.list(SERVICES)) {
			return files.filter(path -> path.toString().endsWith(".java"))
					.filter(path -> read(path).contains("\t@Scheduled("))
					.map(path -> path.getFileName().toString().replace(".java", ""))
					.sorted()
					.toList();
		}
		catch (IOException ex) {
			throw new IllegalStateException("could not list " + SERVICES, ex);
		}
	}

	@Test
	@DisplayName("every scheduled ticker is invoked by the boot runner")
	void everyTickerIsBootTicked() {
		String configuration = read(CONFIGURATION);
		// From the lambda, not from the signature. Taking the whole method passed vacuously: the
		// parameter list names every service as an ObjectProvider type, so deleting a bootTick
		// call left the name still present and the assertion still green.
		int start = configuration.indexOf("ApplicationRunner bootTicks(");
		assertThat(start).as("the boot runner must still be called bootTicks").isPositive();
		int body = configuration.indexOf("return args -> {", start);
		assertThat(body).as("the runner must still be a lambda body this can read").isPositive();
		String bootTicks = configuration.substring(body, configuration.indexOf("\n\t}", body));

		List<String> tickers = tickers();
		assertThat(tickers).as("the scan must find the tickers, or it proves nothing")
				.hasSizeGreaterThanOrEqualTo(4);
		// The method reference, which only an actual bootTick call carries.
		assertThat(tickers).allSatisfy(ticker -> assertThat(bootTicks)
				.as("%s has a @Scheduled method but is not run at boot — the cold-store window "
						+ "it leaves open is invisible until a deploy", ticker)
				.contains(ticker + "::"));
	}
}
