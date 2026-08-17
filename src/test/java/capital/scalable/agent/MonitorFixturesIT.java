package capital.scalable.agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * The base for tests that need the monitor bean to exist.
 *
 * <p>Four classes wanted {@code agent.monitor.enabled=true}, each declared in its own
 * {@code @SpringBootTest} — three identically, one with a private report directory on top.
 * Context caching keys on the merged configuration, so one difference cost a full second boot.
 *
 * <p>Everything here is shared, so every subclass resolves to one cached context.
 *
 * <p>The timer stays dead either way: the test profile sets a day-long interval, so enabling the
 * bean does not start a schedule inside a suite run. A test that wants a cycle calls
 * {@code runOnce(true)} explicitly.
 *
 * <p>Because the context is shared, so is its in-memory state: a class must not assume it runs the
 * first-ever cycle. On unchanged fixture prices repeated cycles stay quiet, which is what keeps
 * that sharing sound.
 */
@TestPropertySource(properties = "agent.monitor.enabled=true")
public abstract class MonitorFixturesIT extends BaseIT {

	/**
	 * One directory for every report the shared context renders — outside the repository, so a
	 * test run never litters {@code output/}.
	 */
	protected static final Path REPORTS = createReportDirectory();

	private static Path createReportDirectory() {
		try {
			return Files.createTempDirectory("agent-it-reports");
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	@DynamicPropertySource
	static void reportDirectory(DynamicPropertyRegistry registry) {
		registry.add("agent.reports.output-dir", REPORTS::toString);
	}
}
