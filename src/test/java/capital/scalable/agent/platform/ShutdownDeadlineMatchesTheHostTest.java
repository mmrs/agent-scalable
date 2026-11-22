package capital.scalable.agent.platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shutdown deadline the agent quotes is the one the host actually enforces.
 *
 * <p>{@code agent.power.shutdown-after} is a copy of {@code DELAY} in the root-owned script
 * {@code bin/install-host.sh} installs from {@code systemd/host/}, and the copy is quoted in the
 * last message anyone reads before the machine goes down.
 *
 * <p>Until this test the two were kept in step by a comment asking for it. A wrong figure there
 * is worse than none: it is specific, so it is believed.
 */
class ShutdownDeadlineMatchesTheHostTest {

	private static final Path SCRIPT = Path.of("/usr/local/sbin/ac-loss-shutdown");

	private static final Path SHIPPED = Path.of("systemd/host/ac-loss-shutdown");

	private static final Path CONFIG = Path.of("src/main/resources/application.yaml");

	/** alert-after is a tunable and lives in the seed; the deadline stays in the yaml. */
	private static final Path SEED = Path.of("src/main/resources/settings-seed.yaml");

	/** {@code DELAY=${AC_LOSS_DELAY:-900}} — the default is the figure that governs. */
	private static final Pattern DELAY =
			Pattern.compile("^DELAY=\\$\\{[A-Z_]+:-(\\d+)}", Pattern.MULTILINE);

	private static final Pattern CONFIGURED =
			Pattern.compile("^\\s*shutdown-after: \"(\\S+)\"$", Pattern.MULTILINE);

	@Test
	@DisplayName("the quoted deadline is the host script's own DELAY")
	void deadlinesAgree() throws IOException {
		// Skipped rather than failed off this host: every other host legitimately has no
		// such rule. The shipped copy is checked everywhere, below.
		Assumptions.assumeTrue(Files.isReadable(SCRIPT),
				SCRIPT + " is not on this host, so there is no deadline to disagree with");

		Duration configured = configuredDeadline();
		// Zero is the documented posture for a host with no shutdown rule: the warning then
		// names the condition and no figure, which cannot be wrong.
		Assumptions.assumeFalse(configured.isZero(),
				"agent.power.shutdown-after is 0s, so no figure is quoted");

		Matcher found = DELAY.matcher(Files.readString(SCRIPT));
		assertThat(found.find())
				.as("%s must declare DELAY=${...:-<seconds>}; this test reads that default", SCRIPT)
				.isTrue();

		assertThat(configured)
				.as("agent.power.shutdown-after says %s, but %s powers the machine off after %ss. "
						+ "The agent quotes the first in the last message before shutdown.",
						configured, SCRIPT, found.group(1))
				.isEqualTo(Duration.ofSeconds(Long.parseLong(found.group(1))));
	}

	@Test
	@DisplayName("the quoted deadline is the shipped script's own DELAY")
	void deadlineMatchesTheShippedScript() throws IOException {
		Duration configured = configuredDeadline();
		Assumptions.assumeFalse(configured.isZero(),
				"agent.power.shutdown-after is 0s, so no figure is quoted");

		Matcher found = DELAY.matcher(Files.readString(SHIPPED));
		assertThat(found.find())
				.as("%s must declare DELAY=${...:-<seconds>}; this test reads that default", SHIPPED)
				.isTrue();
		assertThat(configured)
				.as("agent.power.shutdown-after says %s, but %s waits %ss",
						configured, SHIPPED, found.group(1))
				.isEqualTo(Duration.ofSeconds(Long.parseLong(found.group(1))));
	}

	@Test
	@DisplayName("the installed script is the one this repository ships")
	void installedScriptIsTheShippedOne() throws IOException {
		Assumptions.assumeTrue(Files.isReadable(SCRIPT),
				SCRIPT + " is not on this host, so there is nothing to drift");

		assertThat(Files.readString(SCRIPT))
				.as("%s differs from %s; run bin/install-host.sh, or copy a hand edit back",
						SCRIPT, SHIPPED)
				.isEqualTo(Files.readString(SHIPPED));
	}

	@Test
	@DisplayName("the warning still lands before the machine goes down")
	void theWarningPrecedesTheShutdown() throws IOException {
		// The config comment requires it of alert-after, and the ordering is the whole point:
		// a warning that arrives after the shutdown warns nobody.
		Duration alert = duration(match(Files.readString(SEED),
				Pattern.compile("^\\s*alert-after: \"(\\S+)\"$", Pattern.MULTILINE)));

		assertThat(alert).isLessThan(configuredDeadline());
	}

	private static Duration configuredDeadline() throws IOException {
		return duration(match(Files.readString(CONFIG), CONFIGURED));
	}

	private static String match(String text, Pattern pattern) {
		Matcher found = pattern.matcher(text);
		assertThat(found.find()).as("the configuration must state %s", pattern).isTrue();
		return found.group(1);
	}

	/** The spellings this file uses — "15m", "5m", "900s". */
	private static Duration duration(String value) {
		long amount = Long.parseLong(value.substring(0, value.length() - 1));
		return switch (value.charAt(value.length() - 1)) {
			case 's' -> Duration.ofSeconds(amount);
			case 'm' -> Duration.ofMinutes(amount);
			case 'h' -> Duration.ofHours(amount);
			default -> throw new IllegalArgumentException("unknown duration: " + value);
		};
	}
}
