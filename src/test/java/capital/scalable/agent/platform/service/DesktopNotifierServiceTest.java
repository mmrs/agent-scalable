package capital.scalable.agent.platform.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import capital.scalable.agent.platform.Platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Instrument names come from the broker, so they are untrusted text that ends up in a command.
 */
class DesktopNotifierServiceTest {

	private static DesktopNotifierService on(Platform platform) {
		return new DesktopNotifierService(platform, Duration.ofSeconds(2));
	}

	@Test
	@DisplayName("a platform without a notifier is a no-op, not a failure")
	void unsupportedIsQuiet() {
		// An agent that cannot pop a banner must still monitor.
		assertThat(on(Platform.UNKNOWN).notify("Alert", "Apple past your sell line")).isFalse();
		assertThat(on(Platform.UNKNOWN).argvFor("Alert", "body")).isEmpty();
	}

	/**
	 * The same argv, aimed at {@code /bin/echo} — a real process launch with the hostile text as
	 * arguments, and no banner. This test used to call the real notifier, which popped an actual
	 * notification reading {@code rm -rf /} on the developer's screen on every run of the suite.
	 */
	private static DesktopNotifierService harmless(Platform platform) {
		return new DesktopNotifierService(platform, Duration.ofSeconds(2)) {
			@Override
			List<String> argvFor(String title, String body, String group) {
				List<String> real = super.argvFor(title, body, group);
				if (real.isEmpty()) {
					return real;
				}
				List<String> argv = new ArrayList<>(List.of("/bin/echo"));
				argv.addAll(real.subList(1, real.size()));
				return argv;
			}
		};
	}

	@ParameterizedTest
	@EnumSource(Platform.class)
	@DisplayName("no platform throws, whatever the text")
	void neverThrows(Platform platform) {
		assertThatCode(() -> harmless(platform).notify("Alert \" \\ $(whoami)",
				"body ' ; rm -rf /")).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a missing binary is a false, never an exception")
	void missingBinaryIsQuiet() {
		DesktopNotifierService notifier = new DesktopNotifierService(Platform.MACOS, Duration.ofSeconds(2)) {
			@Override
			List<String> argvFor(String title, String body, String group) {
				return List.of("/nonexistent-notifier-binary", title, body);
			}
		};

		assertThat(notifier.notify("Alert", "body")).isFalse();
	}

	@Test
	@DisplayName("disabled means no process is ever launched")
	void disabledLaunchesNothing() {
		// The test profile's off switch. Telegram is silenced by a blank token; this channel had
		// no equivalent, which is how the suite alerted on a developer's screen.
		DesktopNotifierService notifier = new DesktopNotifierService(Platform.MACOS, Duration.ofSeconds(2),
				false, true, "com.apple.Terminal", "Ping") {
			@Override
			List<String> argvFor(String title, String body, String group) {
				throw new AssertionError("disabled must short-circuit before building a command");
			}
		};

		assertThat(notifier.notify("Alert", "body")).isFalse();
	}

	@Test
	@DisplayName("macOS prefers terminal-notifier, and attributes the banner when it does")
	void terminalNotifierIsPreferred() {
		// The bug this pins: osascript attributes the banner to Script Editor, so it carries that
		// icon and a click opens it. The retired system used terminal-notifier with -sender for
		// exactly this reason, and the port dropped it.
		DesktopNotifierService notifier = new DesktopNotifierService(Platform.MACOS, Duration.ofSeconds(2),
				true, true, "com.apple.Terminal", "Ping");

		List<String> argv = notifier.argvFor("💰 SELL · Apple (AAPL)", "body", "sc-agent.sell.AAPL");

		org.junit.jupiter.api.Assumptions.assumeTrue(
				argv.get(0).endsWith("terminal-notifier"),
				"terminal-notifier is not installed here — the osascript fallback is covered below");
		assertThat(argv).containsSequence("-sender", "com.apple.Terminal");
		assertThat(argv).containsSequence("-group", "sc-agent.sell.AAPL");
		assertThat(argv).containsSequence("-sound", "Ping");
		assertThat(argv).containsSequence("-title", "💰 SELL · Apple (AAPL)");
	}

	@Test
	@DisplayName("without the preference it stays on osascript, sound and all")
	void osascriptFallbackCarriesTheSound() {
		List<String> argv = new DesktopNotifierService(Platform.MACOS, Duration.ofSeconds(2),
				true, false, "com.apple.Terminal", "Ping").argvFor("Alert", "body", "group");

		assertThat(argv.get(0)).isEqualTo("osascript");
		assertThat(argv.get(2)).contains("sound name \"Ping\"");
		// The group has no equivalent here, and inventing one would be a silent no-op.
		assertThat(argv.get(2)).doesNotContain("group");
	}

	@Test
	@DisplayName("the message travels as arguments, never as a shell string")
	void argumentsNotShell() {
		// A company name is broker-supplied text. Built into a shell string, a quote in it
		// becomes a command.
		List<String> argv = on(Platform.LINUX).argvFor("Alert", "Moody's ; rm -rf /");

		assertThat(argv).contains("Moody's ; rm -rf /");
		assertThat(argv).doesNotContain("sh", "-c", "bash");
	}

	@Test
	@DisplayName("linux passes -- so a name starting with a dash is not read as a flag")
	void linuxTerminatesOptions() {
		assertThat(on(Platform.LINUX).argvFor("--help", "body")).containsSequence("--", "--help");
	}

	@Test
	@DisplayName("a quote in an instrument name cannot escape the AppleScript literal")
	void appleScriptQuotingHolds() {
		String script = String.join(" ", on(Platform.MACOS).argvFor("Alert", "Moody\"s Corp"));

		// The quote is escaped, so the literal is not terminated early.
		assertThat(script).contains("Moody\\\"s Corp");
	}

	@Test
	@DisplayName("a backslash is escaped before the quote, not after")
	void backslashIsEscapedFirst() {
		// Escaping in the wrong order turns \" into \\" and re-opens the literal.
		assertThat(DesktopNotifierService.quoteForAppleScript("a\\b")).isEqualTo("\"a\\\\b\"");
		assertThat(DesktopNotifierService.quoteForAppleScript("a\"b")).isEqualTo("\"a\\\"b\"");
		assertThat(DesktopNotifierService.quoteForAppleScript("a\\\"b")).isEqualTo("\"a\\\\\\\"b\"");
	}

	@Test
	@DisplayName("null text does not produce the word null")
	void nullIsEmpty() {
		assertThat(DesktopNotifierService.quoteForAppleScript(null)).isEqualTo("\"\"");
	}
}
