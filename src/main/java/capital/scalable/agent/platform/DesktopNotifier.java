package capital.scalable.agent.platform;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Raises a desktop notification, where the platform has one.
 *
 * <p>Behind the same seam as the supervisor descriptor rather than as an inline OS check, so the
 * application has exactly one place that knows what it is running on.
 *
 * <p>Two properties matter more than the notification itself. A platform without a notifier is a
 * no-op, not a failure — an agent that cannot pop a banner must still monitor. And the message is
 * passed as an argument vector, never interpolated into a shell command: an instrument name is
 * broker-supplied text, and building a shell string from it would make a quotation mark in a
 * company name into a command.
 *
 * <p>On macOS {@code terminal-notifier} is preferred over {@code osascript} when it is installed,
 * which is what the retired system did and what the port dropped. The difference is visible: an
 * {@code osascript} banner is attributed to Script Editor, so it carries that icon and a click
 * opens Script Editor. {@code -sender} fixes the attribution and {@code -group} keys the banner per
 * instrument, so a re-alert on the same holding updates its banner in place instead of stacking a
 * second one.
 */
public class DesktopNotifier {

	/** Where a supervised service must look, since it inherits no login shell's PATH. */
	private static final List<String> LOOKUP = List.of(
			"/opt/homebrew/bin", "/usr/local/bin", "/home/linuxbrew/.linuxbrew/bin");

	private final Platform platform;

	private final Duration timeout;

	private final boolean enabled;

	private final boolean preferTerminalNotifier;

	private final String sender;

	private final String sound;

	public DesktopNotifier(Platform platform, Duration timeout) {
		this(platform, timeout, true, false, "", "");
	}

	/**
	 * @param enabled false makes every notify a no-op — the off switch the test profile needs.
	 *     The Telegram channel is silenced in tests by a blank token; this channel had no
	 *     equivalent, so the suite popped a real banner on the developer's own screen every run.
	 */
	public DesktopNotifier(Platform platform, Duration timeout, boolean enabled,
			boolean preferTerminalNotifier, String sender, String sound) {
		this.platform = platform;
		this.timeout = timeout;
		this.enabled = enabled;
		this.preferTerminalNotifier = preferTerminalNotifier;
		this.sender = sender == null ? "" : sender.strip();
		this.sound = sound == null ? "" : sound.strip();
	}

	public boolean notify(String title, String body) {
		return notify(title, body, "");
	}

	/**
	 * @param group keys the banner, so a re-alert on the same instrument replaces its predecessor
	 *     rather than adding to a stack. Empty means no grouping.
	 * @return true when a notification was raised; false when this platform has none, or the
	 *     attempt failed
	 */
	public boolean notify(String title, String body, String group) {
		if (!this.enabled) {
			return false;   // switched off, which is a configuration, not a failure
		}
		List<String> argv = argvFor(title, body, group);
		if (argv.isEmpty()) {
			return false;   // nothing to do here, and nothing wrong
		}
		try {
			Process process = new ProcessBuilder(argv).redirectErrorStream(true).start();
			if (!process.waitFor(this.timeout.toMillis(), TimeUnit.MILLISECONDS)) {
				process.destroyForcibly();
				return false;
			}
			return process.exitValue() == 0;
		}
		catch (IOException ex) {
			// A missing notifier binary is not an error worth failing a cycle over.
			return false;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	List<String> argvFor(String title, String body) {
		return argvFor(title, body, "");
	}

	/** The command to run, or empty when this platform has no notifier. */
	List<String> argvFor(String title, String body, String group) {
		return switch (this.platform) {
			case MACOS -> macOsArgv(title, body, group);
			case LINUX -> List.of("notify-send", "--", title, body);
			case WINDOWS, UNKNOWN -> List.of();
		};
	}

	private List<String> macOsArgv(String title, String body, String group) {
		String notifier = this.preferTerminalNotifier ? terminalNotifier() : null;
		if (notifier == null) {
			// Fallback: attributed to Script Editor and not clickable, but it is always present.
			String script = "display notification %s with title %s"
					.formatted(quoteForAppleScript(body), quoteForAppleScript(title));
			if (!this.sound.isEmpty()) {
				script += " sound name " + quoteForAppleScript(this.sound);
			}
			return List.of("osascript", "-e", script);
		}
		List<String> argv = new ArrayList<>(
				List.of(notifier, "-title", title, "-message", body));
		if (!group.isBlank()) {
			argv.addAll(List.of("-group", group));
		}
		if (!this.sender.isEmpty()) {
			argv.addAll(List.of("-sender", this.sender));
		}
		if (!this.sound.isEmpty()) {
			argv.addAll(List.of("-sound", this.sound));
		}
		return List.copyOf(argv);
	}

	/** The binary's path, or null when it is not installed. */
	private static String terminalNotifier() {
		List<String> directories = new ArrayList<>(LOOKUP);
		String path = System.getenv("PATH");
		if (path != null) {
			directories.addAll(List.of(path.split(File.pathSeparator)));
		}
		for (String directory : directories) {
			if (directory == null || directory.isBlank()) {
				continue;
			}
			Path candidate = Path.of(directory, "terminal-notifier");
			if (Files.isExecutable(candidate)) {
				return candidate.toString();
			}
		}
		return null;
	}

	/**
	 * AppleScript string literal. A company name containing a quote or backslash would otherwise
	 * end the literal and turn the rest of the name into script.
	 */
	static String quoteForAppleScript(String value) {
		String escaped = (value == null ? "" : value)
				.replace("\\", "\\\\")
				.replace("\"", "\\\"");
		return '"' + escaped + '"';
	}
}
